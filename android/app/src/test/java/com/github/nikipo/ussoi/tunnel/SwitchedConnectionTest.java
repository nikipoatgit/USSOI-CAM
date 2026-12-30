package com.github.nikipo.ussoi.tunnel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.network.CloseCodes;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerSocket;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import ussoi.v1.Error;
import ussoi.v1.IceCandidate;
import ussoi.v1.TunnelPath;
import ussoi.v1.TunnelSignal;
import ussoi.v1.TunnelTransport;

/** The connection with a real WebSocket and a fake UDP path. The server's end is another {@link SwitchedStream}. */
public class SwitchedConnectionTest implements SwitchedConnection.Listener {

    @Rule
    public final Timeout timeout = Timeout.seconds(30);

    private final MockWebServer server = new MockWebServer();
    private final OkHttpClient client = new OkHttpClient();
    private final BlockingQueue<TunnelPath> paths = new LinkedBlockingQueue<>();
    private final BlockingQueue<TunnelSignal> signals = new LinkedBlockingQueue<>();
    private final BlockingQueue<Integer> ends = new LinkedBlockingQueue<>();
    private final ByteArrayOutputStream received = new ByteArrayOutputStream();
    private final ScheduledExecutorService serverThread = Executors.newSingleThreadScheduledExecutor();
    private final RemoteEnd remote = new RemoteEnd();
    private volatile FakeUdp udp;
    private SwitchedConnection connection;

    @Before
    public void setUp() throws Exception {
        server.start();
        serverThread.scheduleWithFixedDelay(() -> remote.stream.tick(now()), 250, 250, TimeUnit.MILLISECONDS);
    }

    @After
    public void tearDown() {
        if (connection != null) connection.abort();
        serverThread.shutdownNow();
        client.dispatcher().executorService().shutdown();
        server.close();
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private void connect(TunnelTransport transport) {
        ServerAddress address = ServerAddress.parse(server.url("/").toString());
        connection = new SwitchedConnection("usb-0", "link", transport,
                (id, on) -> new ServerSocket(client, address.tunnelUrl("usb-0", id), "secret", on),
                (thread, ice, relayOnly, sdp, on) -> udp = new FakeUdp(thread, on), signals::add, this);
    }

    private void acceptSocket() {
        server.enqueue(new MockResponse.Builder().webSocketUpgrade(remote).build());
    }

    private TunnelSignal nextSignal() throws InterruptedException {
        TunnelSignal signal = signals.poll(12, TimeUnit.SECONDS);
        assertNotNull(signal);
        return signal;
    }

    private void expectPath(TunnelPath path) throws InterruptedException {
        assertEquals(path, paths.poll(8, TimeUnit.SECONDS));
    }

    /** Lets the UDP path open, as after an offer. */
    private void openUdp(int number) throws InterruptedException {
        connection.onOffer(number, Collections.emptyList(), "offer");
        while (udp == null) Thread.sleep(5);
        FakeUdp opened = udp;
        serverThread.execute(() -> remote.stream.attach(SwitchedStream.Path.UDP, opened.atServer, now()));
        opened.thread.execute(opened.listener::onOpen);
    }

    private void awaitBytes(ByteArrayOutputStream where, String text) throws InterruptedException {
        for (int i = 0; i < 400 && !where.toString().equals(text); i++) Thread.sleep(20);
        assertEquals(text, where.toString());
    }

    @Test
    public void changesToTheWebSocketAndBackWithoutLosingAByte() throws Exception {
        acceptSocket();
        connect(TunnelTransport.TUNNEL_TRANSPORT_AUTO);
        expectPath(TunnelPath.TUNNEL_PATH_WEBSOCKET);
        TunnelSignal request = nextSignal();
        assertEquals(TunnelTransport.TUNNEL_TRANSPORT_AUTO, request.getRequest().getTransport());
        assertEquals("/ws/device/tunnel?tunnelId=usb-0&linkId=link", server.takeRequest().getTarget());
        connection.send(ByteString.encodeUtf8("a"));
        awaitBytes(remote.received, "a");

        openUdp(request.getPathNumber());
        expectPath(TunnelPath.TUNNEL_PATH_UDP);
        connection.send(ByteString.encodeUtf8("b"));
        awaitBytes(remote.received, "ab");

        udp.blocked = true;
        connection.send(ByteString.encodeUtf8("c"));
        serverThread.execute(() -> remote.stream.write("x".getBytes()));
        expectPath(TunnelPath.TUNNEL_PATH_WEBSOCKET);
        awaitBytes(remote.received, "abc");
        awaitBytes(received, "x");

        udp.blocked = false;
        expectPath(TunnelPath.TUNNEL_PATH_UDP);
        connection.send(ByteString.encodeUtf8("d"));
        awaitBytes(remote.received, "abcd");
        for (int i = 0; i < 100 && connection.queuedBytes() > 0; i++) Thread.sleep(20);
        assertEquals(0, connection.queuedBytes());
        assertTrue(ends.isEmpty());

        connection.close();
        assertTrue(nextSignal().hasLinkClosed());
        while (!udp.closed) Thread.sleep(5);
    }

    @Test
    public void goesOnOverANewNetwork() throws Exception {
        acceptSocket();
        acceptSocket();
        connect(TunnelTransport.TUNNEL_TRANSPORT_AUTO);
        expectPath(TunnelPath.TUNNEL_PATH_WEBSOCKET);
        int first = nextSignal().getPathNumber();
        connection.send(ByteString.encodeUtf8("a"));
        assertTrue(connection.networkChanged());
        connection.send(ByteString.encodeUtf8("b"));
        expectPath(TunnelPath.TUNNEL_PATH_UNSPECIFIED);
        expectPath(TunnelPath.TUNNEL_PATH_WEBSOCKET);
        awaitBytes(remote.received, "ab");
        assertEquals(first + 1, nextSignal().getPathNumber());
        assertTrue(ends.isEmpty());
    }

    @Test
    public void onlyUdpEndsWithoutAPath() throws Exception {
        connect(TunnelTransport.TUNNEL_TRANSPORT_UDP);
        assertEquals((Integer) CloseCodes.NO_UDP_PATH, ends.poll(9, TimeUnit.SECONDS));
        assertEquals(0, server.getRequestCount());
        assertEquals(TunnelTransport.TUNNEL_TRANSPORT_UDP, nextSignal().getRequest().getTransport());
        assertTrue(nextSignal().hasLinkClosed());
    }

    @Test
    public void aRefusalOfUdpEndsOnlyAChoiceThatNeedsIt() throws Exception {
        connect(TunnelTransport.TUNNEL_TRANSPORT_UDP_TURN);
        connection.onSignal(TunnelSignal.newBuilder().setPathNumber(nextSignal().getPathNumber())
                .setError(Error.newBuilder().setMessage("There is no TURN server.")).build());
        assertEquals((Integer) CloseCodes.REFUSED, ends.poll(2, TimeUnit.SECONDS));

        signals.clear();
        acceptSocket();
        connect(TunnelTransport.TUNNEL_TRANSPORT_AUTO);
        connection.onSignal(TunnelSignal.newBuilder().setPathNumber(nextSignal().getPathNumber())
                .setError(Error.newBuilder().setMessage("No.")).build());
        expectPath(TunnelPath.TUNNEL_PATH_WEBSOCKET);
        assertTrue(ends.isEmpty());
    }

    @Override
    public void onOpen() {
    }

    @Override
    public void onMessage(ByteString bytes) {
        received.write(bytes.toByteArray(), 0, bytes.size());
    }

    @Override
    public void onEnd(int code, String reason) {
        ends.add(code);
    }

    @Override
    public void onPath(TunnelPath path) {
        paths.add(path);
    }

    /** The server: one stream that both paths reach. */
    private final class RemoteEnd extends WebSocketListener implements SwitchedStream.Listener {
        final SwitchedStream stream = new SwitchedStream(this);
        final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private SwitchedStream.Channel channel;

        @Override
        public void onOpen(WebSocket ws, Response response) {
            serverThread.execute(() -> {
                channel = packet -> ws.send(ByteString.of(packet));
                stream.attach(SwitchedStream.Path.WEBSOCKET, channel, now());
            });
        }

        @Override
        public void onMessage(WebSocket ws, ByteString bytes) {
            serverThread.execute(() ->
                    stream.received(SwitchedStream.Path.WEBSOCKET, channel, bytes.toByteArray(), now()));
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(code, null);
        }

        @Override
        public void onBytes(byte[] bytes) {
            received.write(bytes, 0, bytes.length);
        }

        @Override
        public void onActivePath(SwitchedStream.Path path) {
        }

        @Override
        public void onForgotten() {
        }
    }

    private final class FakeUdp implements UdpPath {
        final java.util.concurrent.Executor thread;
        final Listener listener;
        /** Loses everything, like a firewall. */
        volatile boolean blocked;
        volatile boolean closed;
        final SwitchedStream.Channel atServer = this::fromServer;

        FakeUdp(java.util.concurrent.Executor thread, Listener listener) {
            this.thread = thread;
            this.listener = listener;
        }

        private void fromServer(byte[] packet) {
            if (!blocked && !closed) thread.execute(() -> listener.onPacket(packet));
        }

        @Override
        public void send(byte[] packet) {
            if (!blocked) serverThread.execute(() -> remote.stream.received(SwitchedStream.Path.UDP, atServer, packet, now()));
        }

        @Override
        public void addCandidate(IceCandidate candidate) {
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
