package com.github.nikipo.ussoi.media.stream;

import android.os.Handler;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Signal;

/**
 * One peer connection with one browser, for either stream mode: offer in, answer out, ICE both ways. All methods and
 * listener calls run on the media thread; library callbacks only post to it.
 * {@link StreamService} creates one for each stream and closes it once. The browser may send another offer later.
 */
final class PeerSession {

    /** What happens on the connection. Nothing is reported after {@link #close}. */
    interface Listener {
        /** The offer is applied: add what this side sends, before the answer is made. */
        void onOfferApplied(PeerConnection connection);

        /** This side of the connection is set up. The answer goes to the browser right after this call. */
        void onAnswerApplied();

        /** The browser opened a data channel. The receiver owns it and must dispose it. */
        void onDataChannel(DataChannel channel);

        /** An answer or ICE candidate for the browser. Candidates come only after the first answer. */
        void onLocalSignal(Signal signal);

        void onConnected();

        /** The connection is interrupted. It may come back by itself, which {@link #onConnected} reports. */
        void onDisconnected();

        /** ICE found no path, or lost it for good. */
        void onFailed();

        /** An offer or answer was refused. The error has a message for the operator. */
        void onNegotiationError(Error error);
    }

    private static final String COMPONENT = "peer";

    private final Handler media;
    private final String requestId;
    private final Listener listener;
    private final PeerConnection connection;
    private final PendingIceCandidates<IceCandidate> remoteIce;
    private final PendingIceCandidates<Signal> localIce;
    private boolean closed;

    /**
     * Creates the connection and then waits for the browser's offer.
     * @param iceServers STUN and TURN servers of this stream. They hold credentials: never log them
     * @param requestId the request that started the stream, for the log
     * @throws MediaException if the library refuses the configuration
     */
    PeerSession(Handler media, RtcRuntime rtc, List<IceServer> iceServers, String requestId, Listener listener)
            throws MediaException {
        this.media = media;
        this.requestId = requestId;
        this.listener = listener;
        connection = rtc.factory().createPeerConnection(configuration(iceServers), new Observer());
        if (connection == null) {
            throw new MediaException(ErrorCode.ERROR_CODE_INTERNAL,
                    "The video connection could not be created. Check the server's ICE settings.");
        }
        remoteIce = new PendingIceCandidates<>(connection::addIceCandidate);
        // Candidates may be ready before the answer is; the browser gets them in the useful order.
        localIce = new PendingIceCandidates<>(listener::onLocalSignal);
    }

    /** Takes an offer or an ICE candidate from the browser. Other signals are logged and ignored. */
    void onSignal(Signal signal) {
        switch (signal.getPayloadCase()) {
            case OFFER_SDP:
                applyOffer(signal.getOfferSdp());
                break;
            case ICE_CANDIDATE:
                ussoi.v1.IceCandidate ice = signal.getIceCandidate();
                // Browsers mark the end of gathering with an empty candidate.
                if (!ice.getCandidate().isEmpty()) {
                    remoteIce.add(new IceCandidate(ice.getSdpMid(), ice.getSdpMlineIndex(), ice.getCandidate()));
                }
                break;
            default:
                MediaLog.w(COMPONENT, requestId, "ignored signal " + signal.getPayloadCase(), null);
        }
    }

    /** Ends the connection and frees it. Dispose data channels and drop senders before this. */
    void close() {
        closed = true;
        connection.dispose();
    }

    private void applyOffer(String sdp) {
        MediaLog.i(COMPONENT, requestId, "offer received");
        connection.setRemoteDescription(new Step("The browser's video offer was not accepted.") {
            @Override
            void done(SessionDescription ignored) {
                remoteIce.release();
                listener.onOfferApplied(connection);
                createAnswer();
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp));
    }

    private void createAnswer() {
        connection.createAnswer(new Step("The phone could not answer the browser's video offer.") {
            @Override
            void done(SessionDescription answer) {
                applyAnswer(answer);
            }
        }, new MediaConstraints());
    }

    private void applyAnswer(SessionDescription answer) {
        connection.setLocalDescription(new Step("The phone could not set up its side of the video connection.") {
            @Override
            void done(SessionDescription ignored) {
                listener.onAnswerApplied();
                listener.onLocalSignal(Signal.newBuilder().setAnswerSdp(answer.description).build());
                localIce.release();
            }
        }, answer);
    }

    /** Runs work on the media thread, unless the session is closed by then. */
    private void post(Runnable work) {
        media.post(() -> {
            if (!closed) work.run();
        });
    }

    /**
     * Turns TCP candidates off, because video goes over UDP only, and keeps gathering, so that a network change finds
     * a new path.
     */
    private static PeerConnection.RTCConfiguration configuration(List<IceServer> servers) {
        List<PeerConnection.IceServer> ice = new ArrayList<>();
        for (IceServer server : servers) {
            if (server.getUrlsCount() == 0) continue;
            ice.add(PeerConnection.IceServer.builder(server.getUrlsList())
                    .setUsername(server.getUsername()).setPassword(server.getCredential()).createIceServer());
        }
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(ice);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        config.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        config.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED;
        config.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        return config;
    }

    /** One asynchronous step of the negotiation. {@code done} runs on the media thread if the step worked. */
    private abstract class Step implements SdpObserver {
        private final String failure;

        /** @param failure text for the operator if the step fails */
        Step(String failure) {
            this.failure = failure;
        }

        /** @param description the created description, or {@code null} after a step that only applies one */
        abstract void done(SessionDescription description);

        @Override
        public void onCreateSuccess(SessionDescription description) {
            post(() -> done(description));
        }

        @Override
        public void onSetSuccess() {
            post(() -> done(null));
        }

        @Override
        public void onCreateFailure(String error) {
            fail();
        }

        @Override
        public void onSetFailure(String error) {
            fail();
        }

        /** The library's own text can quote SDP lines, so it is not logged. */
        private void fail() {
            post(() -> listener.onNegotiationError(MediaException.error(ErrorCode.ERROR_CODE_INTERNAL, failure)));
        }
    }

    /** Passes the connection events that matter to the media thread, and ignores the rest. */
    private final class Observer implements PeerConnection.Observer {
        @Override
        public void onConnectionChange(PeerConnection.PeerConnectionState state) {
            post(() -> {
                MediaLog.i(COMPONENT, requestId, "connection " + state);
                if (state == PeerConnection.PeerConnectionState.CONNECTED) listener.onConnected();
                else if (state == PeerConnection.PeerConnectionState.DISCONNECTED) listener.onDisconnected();
                else if (state == PeerConnection.PeerConnectionState.FAILED) listener.onFailed();
            });
        }

        @Override
        public void onIceCandidate(IceCandidate candidate) {
            Signal signal = Signal.newBuilder().setIceCandidate(ussoi.v1.IceCandidate.newBuilder()
                    .setCandidate(candidate.sdp)
                    .setSdpMid(candidate.sdpMid == null ? "" : candidate.sdpMid)
                    .setSdpMlineIndex(candidate.sdpMLineIndex)).build();
            post(() -> localIce.add(signal));
        }

        @Override
        public void onDataChannel(DataChannel channel) {
            post(() -> listener.onDataChannel(channel));
        }

        @Override
        public void onSignalingChange(PeerConnection.SignalingState state) {
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) {
        }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] candidates) {
        }

        @Override
        public void onAddStream(MediaStream stream) {
        }

        @Override
        public void onRemoveStream(MediaStream stream) {
        }

        @Override
        public void onRenegotiationNeeded() {
        }
    }
}
