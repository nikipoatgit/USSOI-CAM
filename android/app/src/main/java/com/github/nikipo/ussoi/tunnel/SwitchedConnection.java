package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.control.Backoff;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.CloseCodes;
import com.github.nikipo.ussoi.network.ServerConnection;
import com.github.nikipo.ussoi.network.ServerSocket;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import okio.ByteString;
import ussoi.v1.IceServer;
import ussoi.v1.TunnelLinkClosed;
import ussoi.v1.TunnelPath;
import ussoi.v1.TunnelSignal;
import ussoi.v1.TunnelTransport;
import ussoi.v1.TunnelUdpRequest;

/**
 * The connection of one tunnel attempt to the server over UDP, or over UDP and a WebSocket at the same time. The bytes
 * change to the other path when one is blocked, and nothing is lost by that, see {@link SwitchedStream}. A lost path is
 * opened again while the other one works. It ends when no path worked for a while.
 *
 * <p>All state belongs to a thread of its own. The public methods may be called from any thread.
 */
final class SwitchedConnection implements ServerConnection {

    /** Hears about the connection, on its thread. */
    interface Listener extends ServerSocket.Listener {
        /** The way the bytes take now. Unspecified while there is none. */
        void onPath(TunnelPath path);
    }

    /** Opens the WebSocket path. */
    interface WebSocketOpener {
        ServerSocket open(String linkId, ServerSocket.Listener listener);
    }

    /** How long a UDP path may take to work, or stay silent, before a new one is tried. */
    private static final long UDP_LIMIT_MS = 10_000;
    /** Without any path for this long the connection ends. The server keeps its end a little longer. */
    private static final long NO_PATH_LIMIT_MS = 15_000;
    /** The same for the first path if only UDP is allowed. Below the time in which a start must be answered. */
    private static final long FIRST_UDP_LIMIT_MS = 7_500;

    private final String tunnelId;
    private final String linkId;
    private final TunnelTransport transport;
    private final WebSocketOpener webSocketOpener;
    private final UdpPath.Factory udpPaths;
    private final Consumer<TunnelSignal> signals;
    private final Listener listener;
    private final ScheduledThreadPoolExecutor thread;
    private final SwitchedStream stream = new SwitchedStream(new StreamEvents());
    private final Backoff webSocketBackoff = new Backoff(500, 5_000, Math::random);
    private final Backoff udpBackoff = new Backoff(2_000, 60_000, Math::random);
    /** Taken by {@link #send}, but not in {@link #stream} yet. */
    private final AtomicLong posted = new AtomicLong();
    /** Copy of what the stream still keeps, for other threads. */
    private volatile long unconfirmed;
    private volatile boolean over;

    private ServerSocket webSocket;
    /** Grows with every new WebSocket, so that events of an older one are ignored. */
    private int webSocketNumber;
    private UdpPath udp;
    /** The try to open UDP, as in the signals. */
    private int udpNumber;
    /** True from the request to the end of a try. */
    private boolean udpWanted;
    private boolean udpRefused;
    private boolean relayed;
    /** When UDP last worked, or its try began. */
    private long udpWorkedAt;
    private long noPathSince;
    private boolean opened;

    /**
     * Starts to connect and returns at once.
     *
     * @param linkId    names this connection for the server; new for each object
     * @param transport AUTO, UDP or UDP_TURN
     * @param signals   sends a signal to the server, or drops it without a control connection. Called on any thread
     */
    SwitchedConnection(String tunnelId, String linkId, TunnelTransport transport, WebSocketOpener webSocketOpener,
                       UdpPath.Factory udpPaths, Consumer<TunnelSignal> signals, Listener listener) {
        this.tunnelId = tunnelId;
        this.linkId = linkId;
        this.transport = transport;
        this.webSocketOpener = webSocketOpener;
        this.udpPaths = udpPaths;
        this.signals = signals;
        this.listener = listener;
        // Work that comes after the end is dropped.
        thread = new ScheduledThreadPoolExecutor(1, work -> new Thread(work, tunnelId + "-link"),
                new ThreadPoolExecutor.DiscardPolicy());
        run(() -> {
            noPathSince = now();
            openWebSocket();
            openUdp();
        });
        thread.scheduleWithFixedDelay(guarded(this::tick), SwitchedStream.TICK_MS, SwitchedStream.TICK_MS,
                TimeUnit.MILLISECONDS);
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private void run(Runnable work) {
        thread.execute(guarded(work));
    }

    /** Does nothing after the end. An unexpected failure ends the connection instead of stopping it silently. */
    private Runnable guarded(Runnable work) {
        return () -> {
            if (over) return;
            try {
                work.run();
                unconfirmed = stream.waitingBytes();
            } catch (RuntimeException e) {
                AppLog.e("tunnel." + tunnelId, "The connection failed", e);
                end(CloseCodes.LOST, "");
            }
        };
    }

    // ---- For the attempt ----

    @Override
    public boolean send(ByteString bytes) {
        if (over) return false;
        posted.addAndGet(bytes.size());
        run(() -> {
            stream.write(bytes.toByteArray());
            // First here and then there, so that queuedBytes never shows too little.
            unconfirmed = stream.waitingBytes();
            posted.addAndGet(-bytes.size());
        });
        return true;
    }

    @Override
    public long queuedBytes() {
        return posted.get() + unconfirmed;
    }

    @Override
    public void close() {
        if (!over) tellServer();
        finish(false);
    }

    @Override
    public void abort() {
        finish(true);
    }

    /** Lets the server forget the link at once instead of waiting for a path. */
    private void tellServer() {
        signals.accept(signal(0).setLinkClosed(TunnelLinkClosed.getDefaultInstance()).build());
    }

    /** Closes both paths on the thread and then ends it. A second call does nothing. */
    private void finish(boolean abort) {
        over = true;
        thread.execute(() -> {
            closeWebSocket(abort);
            closeUdp();
            thread.shutdownNow();
        });
    }

    /** Both paths are opened again over the new network. The stream goes on where it stopped. */
    @Override
    public boolean networkChanged() {
        if (over) return false;
        run(() -> {
            closeWebSocket(true);
            closeUdp();
            udpRefused = false;
            webSocketBackoff.reset();
            udpBackoff.reset();
            openWebSocket();
            openUdp();
        });
        return true;
    }

    /** UDP needs the control connection for its signals, so a try that was waiting starts now. */
    @Override
    public void serverReachable() {
        run(() -> {
            udpRefused = false;
            udpBackoff.reset();
            if (stream.works(SwitchedStream.Path.UDP)) return;
            closeUdp();
            openUdp();
        });
    }

    // ---- WebSocket ----

    private void openWebSocket() {
        if (transport != TunnelTransport.TUNNEL_TRANSPORT_AUTO) return;
        int number = ++webSocketNumber;
        // The first event may come before the socket is returned, but it waits for this thread.
        webSocket = webSocketOpener.open(linkId, new ServerSocket.Listener() {
            private void ifCurrent(Runnable work) {
                run(() -> {
                    if (webSocketNumber == number && webSocket != null) work.run();
                });
            }

            @Override
            public void onOpen() {
                ifCurrent(() -> stream.attach(SwitchedStream.Path.WEBSOCKET, webSocketChannel(webSocket), now()));
            }

            @Override
            public void onMessage(ByteString bytes) {
                ifCurrent(() -> stream.received(SwitchedStream.Path.WEBSOCKET, webSocketChannel, bytes.toByteArray(), now()));
            }

            @Override
            public void onEnd(int code, String reason) {
                ifCurrent(() -> webSocketEnded(code, reason));
            }
        });
    }

    /** The channel of the current socket, as the stream knows it. */
    private SwitchedStream.Channel webSocketChannel;

    private SwitchedStream.Channel webSocketChannel(ServerSocket socket) {
        webSocketChannel = packet -> socket.send(ByteString.of(packet));
        return webSocketChannel;
    }

    private void webSocketEnded(int code, String reason) {
        if (code == CloseCodes.REPLACED) {
            end(code, reason);
            return;
        }
        closeWebSocket(true);
        int number = webSocketNumber;
        after(webSocketBackoff.next(), () -> {
            if (webSocket == null && webSocketNumber == number) openWebSocket();
        });
    }

    private void closeWebSocket(boolean abort) {
        if (webSocket == null) return;
        ServerSocket old = webSocket;
        webSocket = null;
        if (webSocketChannel != null) stream.detach(SwitchedStream.Path.WEBSOCKET, webSocketChannel, now());
        webSocketChannel = null;
        if (abort) old.abort();
        else old.close();
    }

    // ---- UDP ----

    /** Asks the server for an offer. */
    private void openUdp() {
        if (udpRefused || udpWanted) return;
        udpWanted = true;
        udpWorkedAt = now();
        signals.accept(signal(++udpNumber).setRequest(TunnelUdpRequest.newBuilder().setTransport(transport)).build());
    }

    private TunnelSignal.Builder signal(int number) {
        return TunnelSignal.newBuilder().setTunnelId(tunnelId).setLinkId(linkId).setPathNumber(number);
    }

    /**
     * The server made an offer. Its candidates may follow at once.
     *
     * @param iceServers never log them
     */
    void onOffer(int pathNumber, List<IceServer> iceServers, String sdp) {
        run(() -> {
            if (pathNumber != udpNumber || !udpWanted || udp != null) return;
            relayed = false;
            Executor sameThread = this::run;
            udp = udpPaths.open(sameThread, iceServers, transport == TunnelTransport.TUNNEL_TRANSPORT_UDP_TURN, sdp,
                    new UdpEvents(pathNumber));
        });
    }

    /** A signal of the server that needs no decryption: a candidate, or why there is no offer. */
    void onSignal(TunnelSignal signal) {
        run(() -> {
            if (signal.getPathNumber() != udpNumber || !udpWanted) return;
            if (signal.hasIceCandidate()) {
                if (udp != null) udp.addCandidate(signal.getIceCandidate());
            } else if (signal.hasError()) {
                AppLog.w("tunnel." + tunnelId, "No UDP: " + signal.getError().getMessage());
                closeUdp();
                udpRefused = true;
                if (transport != TunnelTransport.TUNNEL_TRANSPORT_AUTO) {
                    end(CloseCodes.REFUSED, signal.getError().getMessage());
                }
            }
        });
    }

    /** The try failed or the path is gone. Another one follows after a while. */
    private void udpEnded() {
        closeUdp();
        int number = udpNumber;
        after(udpBackoff.next(), () -> {
            if (udpNumber == number) openUdp();
        });
    }

    private void closeUdp() {
        udpWanted = false;
        if (udp == null) return;
        UdpPath old = udp;
        udp = null;
        stream.detach(SwitchedStream.Path.UDP, old, now());
        old.close();
    }

    private final class UdpEvents implements UdpPath.Listener {
        private final int number;

        UdpEvents(int number) {
            this.number = number;
        }

        @Override
        public void onAnswer(String sdp) {
            signals.accept(signal(number).setAnswerSdp(sdp).build());
        }

        @Override
        public void onLocalCandidate(ussoi.v1.IceCandidate candidate) {
            signals.accept(signal(number).setIceCandidate(candidate).build());
        }

        @Override
        public void onOpen() {
            if (udp != null) stream.attach(SwitchedStream.Path.UDP, udp, now());
        }

        @Override
        public void onPacket(byte[] packet) {
            if (udp != null) stream.received(SwitchedStream.Path.UDP, udp, packet, now());
        }

        @Override
        public void onRelayed(boolean now) {
            if (relayed == now) return;
            relayed = now;
            if (stream.activePath() == SwitchedStream.Path.UDP) listener.onPath(path());
        }

        @Override
        public void onEnd() {
            udpEnded();
        }
    }

    // ---- Life ----

    private void after(long delayMs, Runnable work) {
        thread.schedule(guarded(work), delayMs, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        long now = now();
        stream.tick(now);
        if (stream.works(SwitchedStream.Path.UDP)) udpWorkedAt = now;
        else if (udpWanted && now - udpWorkedAt > UDP_LIMIT_MS) udpEnded();
        if (stream.activePath() != null) return;
        boolean onlyUdp = transport != TunnelTransport.TUNNEL_TRANSPORT_AUTO;
        if (now - noPathSince < (onlyUdp && !opened ? FIRST_UDP_LIMIT_MS : NO_PATH_LIMIT_MS)) return;
        if (!onlyUdp) end(CloseCodes.LOST, "");
        else if (transport == TunnelTransport.TUNNEL_TRANSPORT_UDP) {
            end(CloseCodes.NO_UDP_PATH, "There is no direct UDP path between the phone and the server.");
        } else end(CloseCodes.NO_UDP_PATH, "The phone and the server do not reach each other through a TURN server.");
    }

    /** Reports the end once. The attempt closes the connection then. */
    private void end(int code, String reason) {
        if (over) return;
        if (code != CloseCodes.REPLACED) tellServer();
        finish(false);
        listener.onEnd(code, reason);
    }

    private TunnelPath path() {
        SwitchedStream.Path active = stream.activePath();
        if (active == null) return TunnelPath.TUNNEL_PATH_UNSPECIFIED;
        if (active == SwitchedStream.Path.WEBSOCKET) return TunnelPath.TUNNEL_PATH_WEBSOCKET;
        return relayed ? TunnelPath.TUNNEL_PATH_UDP_TURN : TunnelPath.TUNNEL_PATH_UDP;
    }

    private final class StreamEvents implements SwitchedStream.Listener {
        @Override
        public void onBytes(byte[] bytes) {
            listener.onMessage(ByteString.of(bytes));
        }

        @Override
        public void onActivePath(SwitchedStream.Path active) {
            AppLog.i("tunnel." + tunnelId, "bytes go over " + (active == null ? "no path" : active.toString()));
            if (active == null) noPathSince = now();
            else if (active == SwitchedStream.Path.UDP) udpBackoff.reset();
            else webSocketBackoff.reset();
            listener.onPath(path());
            if (active != null && !opened) {
                opened = true;
                listener.onOpen();
            }
        }

        @Override
        public void onForgotten() {
            // Later, because the stream is still at work.
            run(() -> end(CloseCodes.LOST, ""));
        }
    }
}
