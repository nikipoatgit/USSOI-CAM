package com.github.nikipo.ussoi.tunnel;

import android.content.Context;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.RtcLibrary;

import org.webrtc.CandidatePairChangeEvent;
import org.webrtc.DataChannel;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import ussoi.v1.IceCandidate;
import ussoi.v1.IceServer;

/**
 * UDP paths as WebRTC data channels: the server offers one, the phone answers. {@link TunnelManager} has one object
 * for all tunnels. The library's threads run only while at least one path is open.
 */
final class WebRtcUdpPaths implements UdpPath.Factory {

    private static final String COMPONENT = "tunnel.udp";

    private final Context context;
    private PeerConnectionFactory factory;
    private int users;

    WebRtcUdpPaths(Context context) {
        this.context = context;
    }

    private synchronized PeerConnectionFactory acquire() {
        if (factory == null) {
            RtcLibrary.load(context);
            factory = PeerConnectionFactory.builder().createPeerConnectionFactory();
        }
        users++;
        return factory;
    }

    private synchronized void release() {
        if (--users > 0) return;
        factory.dispose();
        factory = null;
    }

    @Override
    public UdpPath open(Executor thread, List<IceServer> iceServers, boolean relayOnly, String offerSdp,
                        UdpPath.Listener listener) {
        Path path = new Path(thread, listener);
        path.start(iceServers, relayOnly, offerSdp);
        return path;
    }

    private final class Path implements UdpPath {
        private final Executor thread;
        private final Listener listener;
        private PeerConnection connection;
        private DataChannel channel;
        /** Whether the server's offer is applied. Before that the library takes no candidates. */
        private boolean offered;
        private final List<org.webrtc.IceCandidate> early = new ArrayList<>();
        /** Own candidates found before the answer was sent. Null once it was. */
        private List<IceCandidate> ownEarly = new ArrayList<>();
        private boolean closed;

        Path(Executor thread, Listener listener) {
            this.thread = thread;
            this.listener = listener;
        }

        /** Leaves the library's thread, which must not be used to call the library. */
        private void post(Runnable work) {
            thread.execute(() -> {
                if (!closed) work.run();
            });
        }

        void start(List<IceServer> iceServers, boolean relayOnly, String offerSdp) {
            connection = acquire().createPeerConnection(configuration(iceServers, relayOnly), new Observer());
            if (connection == null) {
                fail("the connection could not be created");
                return;
            }
            connection.setRemoteDescription(new Step() {
                @Override
                void done(SessionDescription ignored) {
                    offered = true;
                    for (org.webrtc.IceCandidate candidate : early) connection.addIceCandidate(candidate);
                    early.clear();
                    createAnswer();
                }
            }, new SessionDescription(SessionDescription.Type.OFFER, offerSdp));
        }

        private void createAnswer() {
            connection.createAnswer(new Step() {
                @Override
                void done(SessionDescription answer) {
                    connection.setLocalDescription(new Step() {
                        @Override
                        void done(SessionDescription ignored) {
                            listener.onAnswer(answer.description);
                            for (IceCandidate candidate : ownEarly) listener.onLocalCandidate(candidate);
                            ownEarly = null;
                        }
                    }, answer);
                }
            }, new MediaConstraints());
        }

        @Override
        public void addCandidate(IceCandidate candidate) {
            org.webrtc.IceCandidate ice = new org.webrtc.IceCandidate(candidate.getSdpMid(),
                    candidate.getSdpMlineIndex(), candidate.getCandidate());
            if (closed) return;
            if (offered) connection.addIceCandidate(ice);
            else early.add(ice);
        }

        @Override
        public void send(byte[] packet) {
            // If the channel is closing, its end is reported.
            if (channel != null) channel.send(new DataChannel.Buffer(ByteBuffer.wrap(packet), true));
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (channel != null) {
                channel.unregisterObserver();
                channel.dispose();
                channel = null;
            }
            if (connection != null) connection.dispose();
            release();
        }

        private void fail(String why) {
            AppLog.w(COMPONENT, why);
            post(listener::onEnd);
        }

        private void opened(DataChannel opened) {
            channel = opened;
            channel.registerObserver(new DataChannel.Observer() {
                @Override
                public void onBufferedAmountChange(long previous) {
                }

                @Override
                public void onStateChange() {
                    post(Path.this::checkState);
                }

                @Override
                public void onMessage(DataChannel.Buffer buffer) {
                    // The buffer is only valid now.
                    byte[] packet = new byte[buffer.data.remaining()];
                    buffer.data.get(packet);
                    post(() -> {
                        checkState();
                        listener.onPacket(packet);
                    });
                }
            });
            checkState();
        }

        private boolean reportedOpen;

        /** Reports the opening once, also if it happened before the observer was there. */
        private void checkState() {
            if (channel == null) return;
            DataChannel.State state = channel.state();
            if (state == DataChannel.State.OPEN && !reportedOpen) {
                reportedOpen = true;
                listener.onOpen();
            } else if (state == DataChannel.State.CLOSED) {
                listener.onEnd();
            }
        }

        /** One step of the negotiation. {@code done} runs on the owner's thread if it worked. */
        private abstract class Step implements SdpObserver {
            abstract void done(SessionDescription description);

            @Override
            public void onCreateSuccess(SessionDescription description) {
                post(() -> done(description));
            }

            @Override
            public void onSetSuccess() {
                post(() -> done(null));
            }

            /** The library's own text can quote SDP lines, so it is not logged. */
            @Override
            public void onCreateFailure(String error) {
                fail("the offer of the server could not be answered");
            }

            @Override
            public void onSetFailure(String error) {
                fail("the offer of the server was not accepted");
            }
        }

        private final class Observer implements PeerConnection.Observer {
            @Override
            public void onConnectionChange(PeerConnection.PeerConnectionState state) {
                AppLog.i(COMPONENT, "connection " + state);
                if (state == PeerConnection.PeerConnectionState.FAILED) post(listener::onEnd);
            }

            @Override
            public void onIceCandidate(org.webrtc.IceCandidate candidate) {
                IceCandidate own = IceCandidate.newBuilder().setCandidate(candidate.sdp)
                        .setSdpMid(candidate.sdpMid == null ? "" : candidate.sdpMid)
                        .setSdpMlineIndex(candidate.sdpMLineIndex).build();
                post(() -> {
                    if (ownEarly != null) ownEarly.add(own);
                    else listener.onLocalCandidate(own);
                });
            }

            @Override
            public void onSelectedCandidatePairChanged(CandidatePairChangeEvent event) {
                boolean relayed = event.local.sdp.contains(" typ relay") || event.remote.sdp.contains(" typ relay");
                post(() -> listener.onRelayed(relayed));
            }

            @Override
            public void onDataChannel(DataChannel opened) {
                post(() -> opened(opened));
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
            public void onIceCandidatesRemoved(org.webrtc.IceCandidate[] candidates) {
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

    private static PeerConnection.RTCConfiguration configuration(List<IceServer> servers, boolean relayOnly) {
        List<PeerConnection.IceServer> ice = new ArrayList<>();
        for (IceServer server : servers) {
            if (server.getUrlsCount() == 0) continue;
            ice.add(PeerConnection.IceServer.builder(server.getUrlsList())
                    .setUsername(server.getUsername()).setPassword(server.getCredential()).createIceServer());
        }
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(ice);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED;
        config.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
        if (relayOnly) config.iceTransportsType = PeerConnection.IceTransportsType.RELAY;
        return config;
    }
}
