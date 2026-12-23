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
 * One peer connection with one browser, for either stream mode: offer in, answer out, ICE both ways.
 * All methods and listener calls run on the media thread; library callbacks only post to it.
 */
final class PeerSession {

    interface Listener {
        /** The offer is applied: add what this side sends, before the answer is made. */
        void onOfferApplied(PeerConnection connection);

        void onAnswerApplied();

        void onDataChannel(DataChannel channel);

        void onLocalSignal(Signal signal);

        void onConnected();

        void onDisconnected();

        void onFailed();

        void onNegotiationError(Error error);
    }

    private static final String COMPONENT = "peer";

    private final Handler media;
    private final String requestId;
    private final Listener listener;
    private final PeerConnection connection;
    private final PendingIce<IceCandidate> remoteIce;
    private final PendingIce<Signal> localIce;
    private boolean closed;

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
        remoteIce = new PendingIce<>(connection::addIceCandidate);
        // Candidates may be ready before the answer is; the browser gets them in the useful order.
        localIce = new PendingIce<>(listener::onLocalSignal);
    }

    void onSignal(Signal signal) {
        switch (signal.getKindCase()) {
            case OFFER_SDP:
                applyOffer(signal.getOfferSdp());
                break;
            case ICE:
                ussoi.v1.IceCandidate ice = signal.getIce();
                // Browsers mark the end of gathering with an empty candidate.
                if (!ice.getCandidate().isEmpty()) {
                    remoteIce.add(new IceCandidate(ice.getSdpMid(), ice.getSdpMlineIndex(), ice.getCandidate()));
                }
                break;
            default:
                MediaLog.w(COMPONENT, requestId, "ignored signal " + signal.getKindCase(), null);
        }
    }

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

    private void post(Runnable work) {
        media.post(() -> {
            if (!closed) work.run();
        });
    }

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

    /** One asynchronous step of the negotiation. */
    private abstract class Step implements SdpObserver {
        private final String failure;

        Step(String failure) {
            this.failure = failure;
        }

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
            Signal signal = Signal.newBuilder().setIce(ussoi.v1.IceCandidate.newBuilder()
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
