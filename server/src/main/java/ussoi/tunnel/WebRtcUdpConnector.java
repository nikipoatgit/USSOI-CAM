package ussoi.tunnel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tel.schich.libdatachannel.DataChannel;
import tel.schich.libdatachannel.DataChannelCallback;
import tel.schich.libdatachannel.LibDataChannel;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.PeerState;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * UDP paths as WebRTC data channels, with the native library libdatachannel. It finds a way through NATs and encrypts.
 * The channel is reliable and ordered. There is one object for the whole server.
 */
public final class WebRtcUdpConnector implements UdpConnector {
    /** The label of the data channel, as in proto/README.md. */
    static final String LABEL = "tunnel";
    private static final Logger log = LoggerFactory.getLogger(WebRtcUdpConnector.class);

    /** Creates and closes connections, because the library may block for a moment then. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("udp").daemon().factory());
    private final boolean available = load();

    /** Loads the native library. Without it everything else still works. */
    private static boolean load() {
        try {
            LibDataChannel.initialize();
            return true;
        } catch (LinkageError | RuntimeException e) {
            log.warn("tunnels use WebSocket only, because the library for UDP cannot be loaded (on Linux it needs"
                    + " OpenSSL 3 and zstd): {}", e.getMessage());
            return false;
        }
    }

    @Override
    public boolean available() {
        return available;
    }

    @Override
    public Connection open(List<String> iceServers, Events events) {
        RtcConnection connection = new RtcConnection(events);
        connection.run(() -> connection.start(iceServers));
        return connection;
    }

    @Override
    public void close() {
        worker.shutdown();
    }

    private final class RtcConnection implements Connection {
        private final Events events;
        // Only the worker changes these.
        private PeerConnection peer;
        private volatile DataChannel channel;
        private volatile boolean closed;

        RtcConnection(Events events) {
            this.events = events;
        }

        /** Runs work of the library, unless the connection is closed. A failure ends the connection. */
        void run(Runnable work) {
            try {
                worker.execute(() -> {
                    if (closed) return;
                    try {
                        work.run();
                    } catch (RuntimeException e) {
                        // The text may quote addresses with a login, so it is not logged.
                        log.warn("a UDP path failed: {}", e.getClass().getSimpleName());
                        ended();
                    }
                });
            } catch (RejectedExecutionException e) {
                // The server is stopping.
            }
        }

        private void start(List<String> iceServers) {
            peer = PeerConnection.createPeer(PeerConnectionConfiguration.DEFAULT
                    .withIceServers(iceServers.stream().map(URI::create).toList()));
            peer.onLocalDescription.register((p, sdp, type) -> events.onOffer(sdp));
            peer.onLocalCandidate.register((p, candidate, mid) -> events.onLocalCandidate(candidate, mid));
            peer.onStateChange.register((p, state) -> {
                if (state == PeerState.RTC_FAILED || state == PeerState.RTC_CLOSED) ended();
            });
            // This makes the offer.
            DataChannel created = peer.createDataChannel(LABEL);
            created.onMessage.register(DataChannelCallback.Message.handleBinary((c, buffer) -> {
                // The buffer belongs to the library and is only valid now.
                byte[] packet = new byte[buffer.remaining()];
                buffer.get(packet);
                events.onPacket(packet);
            }));
            created.onClosed.register(c -> ended());
            created.onOpen.register(c -> {
                channel = created;
                events.onOpen();
            });
        }

        private void ended() {
            if (!closed) events.onEnd();
        }

        @Override
        public void answer(String sdp) {
            run(() -> peer.setAnswer(sdp));
        }

        @Override
        public void remoteCandidate(String candidate, String mid) {
            run(() -> {
                try {
                    peer.addRemoteCandidate(candidate, mid);
                } catch (RuntimeException e) {
                    // One that this side cannot use, such as an unknown kind. Others may work.
                    log.debug("a candidate was not accepted");
                }
            });
        }

        @Override
        public void send(byte[] packet) {
            DataChannel open = channel;
            if (open == null || closed) return;
            ByteBuffer direct = ByteBuffer.allocateDirect(packet.length).put(packet).flip();
            try {
                open.sendMessage(direct);
            } catch (RuntimeException e) {
                run(this::ended);
            }
        }

        @Override
        public void close() {
            run(() -> {
                closed = true;
                if (peer != null) peer.close();
            });
        }
    }
}
