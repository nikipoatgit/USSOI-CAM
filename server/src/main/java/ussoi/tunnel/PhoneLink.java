package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.v1.IceCandidate;
import ussoi.v1.TunnelSignal;
import ussoi.v1.TunnelUdpOffer;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The server's end of one connection to a serial device, over UDP, a WebSocket or both, see {@link SwitchedStream}.
 * The phone gives it an id and decides which paths there are. It lives longer than each path, so that nothing is lost
 * when one breaks. {@link Tunnel} creates it. All methods run on the event loop of the tunnel.
 */
final class PhoneLink implements Tunnel.PhoneSide {
    /** Without any path for this long the phone is gone. A little longer than the phone itself tries. */
    static final long NO_PATH_LIMIT_MS = 20_000;
    /** While more waits for the phone, the controller is not read. */
    private static final long MAX_WAITING_BYTES = 256 * 1024;
    private static final Logger log = LoggerFactory.getLogger(PhoneLink.class);

    private final String id;
    private final String label;
    private final EventExecutor loop;
    private final Tunnel tunnel;
    private final SwitchedStream stream = new SwitchedStream(new StreamEvents());
    private final Future<?> timer;
    private Channel webSocket;
    private SwitchedStream.Channel webSocketPath;
    private UdpConnector.Connection udp;
    /** The try that {@link #udp} belongs to. */
    private int udpNumber;
    private long noPathSince = now();
    private boolean wasWritable = true;
    private boolean ended;

    PhoneLink(String id, String label, EventExecutor loop, Tunnel tunnel) {
        this.id = id;
        this.label = label;
        this.loop = loop;
        this.tunnel = tunnel;
        timer = loop.scheduleWithFixedDelay(this::tick, SwitchedStream.TICK_MS, SwitchedStream.TICK_MS, TimeUnit.MILLISECONDS);
    }

    String id() {
        return id;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    // ---- Paths ----

    void webSocketOpened(Channel channel, SwitchedStream.Channel path) {
        if (webSocket != null) SocketHandler.close(webSocket, CloseCode.REPLACED, "replaced by a newer connection");
        webSocket = channel;
        webSocketPath = path;
        stream.attach(SwitchedStream.Path.WEBSOCKET, path, now());
    }

    void webSocketClosed(SwitchedStream.Channel path) {
        if (path != webSocketPath) return;
        webSocket = null;
        webSocketPath = null;
        stream.detach(SwitchedStream.Path.WEBSOCKET, path, now());
    }

    void received(SwitchedStream.Path path, SwitchedStream.Channel from, byte[] packet) {
        if (ended) return;
        stream.received(path, from, packet, now());
        // An acknowledgement may have made room.
        if (isWritable() != wasWritable) {
            wasWritable = !wasWritable;
            tunnel.writabilityChanged();
        }
    }

    /**
     * Starts a new UDP path, which replaces an older one.
     *
     * @param signal the request of the phone
     * @param iceServers for this side, see {@link UdpConnector#open}
     * @param reply sends signals to the phone. May be called from any thread
     */
    void openUdp(TunnelSignal signal, UdpConnector connector, List<String> iceServers, Consumer<TunnelSignal> reply) {
        if (ended || udp != null && signal.getPathNumber() <= udpNumber) return;
        closeUdp();
        udpNumber = signal.getPathNumber();
        TunnelSignal.Builder answer = TunnelSignal.newBuilder().setTunnelId(signal.getTunnelId())
                .setLinkId(id).setPathNumber(udpNumber);
        udp = connector.open(iceServers, new UdpEvents(udpNumber, answer.build(), reply));
    }

    /** Takes what the phone says about its UDP path. */
    void udpSignal(TunnelSignal signal) {
        if (udp == null || signal.getPathNumber() != udpNumber) return;
        switch (signal.getPayloadCase()) {
            case ANSWER_SDP -> udp.answer(signal.getAnswerSdp());
            case ICE_CANDIDATE -> udp.remoteCandidate(signal.getIceCandidate().getCandidate(), signal.getIceCandidate().getSdpMid());
            default -> { }
        }
    }

    private void closeUdp() {
        if (udp == null) return;
        UdpConnector.Connection old = udp;
        udp = null;
        stream.detach(SwitchedStream.Path.UDP, old, now());
        old.close();
    }

    /** Brings the events of one UDP path to the event loop, where those of an older one are ignored. */
    private final class UdpEvents implements UdpConnector.Events {
        private final int number;
        private final TunnelSignal answer;
        private final Consumer<TunnelSignal> reply;

        UdpEvents(int number, TunnelSignal answer, Consumer<TunnelSignal> reply) {
            this.number = number;
            this.answer = answer;
            this.reply = reply;
        }

        private void onLoop(Runnable work) {
            loop.execute(() -> {
                if (udp != null && udpNumber == number) work.run();
            });
        }

        @Override
        public void onOffer(String sdp) {
            reply.accept(answer.toBuilder().setOffer(TunnelUdpOffer.newBuilder().setSdp(sdp)).build());
        }

        @Override
        public void onLocalCandidate(String candidate, String mid) {
            reply.accept(answer.toBuilder().setIceCandidate(IceCandidate.newBuilder().setCandidate(candidate).setSdpMid(mid)).build());
        }

        @Override
        public void onOpen() {
            onLoop(() -> stream.attach(SwitchedStream.Path.UDP, udp, now()));
        }

        @Override
        public void onPacket(byte[] packet) {
            onLoop(() -> received(SwitchedStream.Path.UDP, udp, packet));
        }

        @Override
        public void onEnd() {
            onLoop(PhoneLink.this::closeUdp);
        }
    }

    // ---- Life ----

    private void tick() {
        stream.tick(now());
        if (stream.activePath() == null && now() - noPathSince > NO_PATH_LIMIT_MS) end("no path to the phone any more");
    }

    /** Ends the link because the phone closed it or is gone. */
    void end(String reason) {
        close(CloseCode.HEARTBEAT_LOST, reason);
        tunnel.linkEnded(this, reason);
    }

    @Override
    public void close(int code, String reason) {
        if (ended) return;
        ended = true;
        timer.cancel(false);
        closeUdp();
        if (webSocket != null) SocketHandler.close(webSocket, code, reason);
    }

    // ---- For the tunnel ----

    @Override
    public boolean isConnected() {
        return stream.activePath() != null;
    }

    @Override
    public void send(ByteBuf bytes) {
        stream.write(ByteBufUtil.getBytes(bytes));
        wasWritable = isWritable();
    }

    @Override
    public boolean isWritable() {
        return stream.waitingBytes() < MAX_WAITING_BYTES;
    }

    @Override
    public void setReading(boolean reading) {
        stream.setPaused(!reading);
    }

    private final class StreamEvents implements SwitchedStream.Listener {
        @Override
        public void onBytes(byte[] bytes) {
            tunnel.receivedFromLink(PhoneLink.this, Unpooled.wrappedBuffer(bytes));
        }

        @Override
        public void onActivePath(SwitchedStream.Path path) {
            if (ended) return;
            if (path == null) noPathSince = now();
            log.info("{}: serial data over {}", label, path == null ? "no path" : path);
            tunnel.linkChanged(PhoneLink.this, path == null ? "no path to the phone" : "phone reachable");
        }

        @Override
        public void onForgotten() {
            loop.execute(() -> end("the phone started a new connection"));
        }
    }
}
