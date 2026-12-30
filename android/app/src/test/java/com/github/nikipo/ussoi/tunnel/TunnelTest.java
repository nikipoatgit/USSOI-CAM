package com.github.nikipo.ussoi.tunnel;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.network.CloseCodes;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerSocket;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import okhttp3.OkHttpClient;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import ussoi.v1.ErrorCode;
import ussoi.v1.Response;
import ussoi.v1.TunnelState;
import ussoi.v1.TunnelTransport;
import ussoi.v1.TunnelState.Phase;

/** A real tunnel over a real WebSocket on this computer; only the serial device is a fake. */
public class TunnelTest {

    private static final int WAIT_S = 5;

    @Rule
    public final Timeout timeout = Timeout.seconds(20);

    private final MockWebServer server = new MockWebServer();
    private final OkHttpClient client = new OkHttpClient();
    private final ScheduledExecutorService control = Executors.newSingleThreadScheduledExecutor();
    private final BlockingQueue<TunnelState> states = new LinkedBlockingQueue<>();
    private final BlockingQueue<Response> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<FakeLink> links = new LinkedBlockingQueue<>();
    private final BlockingQueue<TunnelTransport> transports = new LinkedBlockingQueue<>();
    private Tunnel tunnel;
    private volatile boolean deviceOpens = true;

    @Before
    public void setUp() throws IOException {
        server.start();
        ServerAddress address = ServerAddress.parse(server.url("/").toString());
        TunnelConfig config = TunnelConfig.bluetooth("00:11:22:33:44:55", "Autopilot");
        tunnel = new Tunnel(config, TunnelTransport.TUNNEL_TRANSPORT_WEBSOCKET, new FastScheduler(), (transport, previous, events) -> {
            transports.add(transport);
            FakeLink link = new FakeLink(deviceOpens);
            links.add(link);
            return new TunnelAttempt(config.id, link,
                    on -> new ServerSocket(client, address.tunnelUrl(config.id), "secret", on), previous, events);
        }, (changed, error) -> states.add(changed.state()));
    }

    @After
    public void tearDown() {
        control.execute(() -> tunnel.stop("end"));
        control.shutdown();
        client.dispatcher().executorService().shutdown();
        server.close();
    }

    @Test
    public void carriesBytesBothWaysInOrder() throws Exception {
        ServerSide remote = expectSocket();
        FakeLink link = open();
        RecordedRequest request = server.takeRequest();
        assertEquals("/ws/device/tunnel?tunnelId=bt-001122334455", request.getTarget());
        assertEquals("Bearer secret", request.getHeaders().get("Authorization"));

        byte[] up = numbered(50_000, 1);
        byte[] down = numbered(50_000, 7);
        for (int i = 0; i < up.length; i += 500) {
            link.incoming.add(Arrays.copyOfRange(up, i, i + 500));
            remote.socket().send(ByteString.of(down, i, 500));
        }
        assertArrayEquals(up, remote.received.await(up.length));
        assertArrayEquals(down, link.written.await(down.length));
    }

    @Test
    public void reopensAfterTheDeviceIsLost() throws Exception {
        expectSocket();
        ServerSide second = expectSocket();
        FakeLink first = open();

        first.close();
        assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_NOT_FOUND);
        expectPhase(Phase.PHASE_OPENING);
        expectPhase(Phase.PHASE_OPEN);

        FakeLink reopened = nextLink();
        reopened.incoming.add(new byte[]{1, 2, 3});
        assertArrayEquals(new byte[]{1, 2, 3}, second.received.await(3));
    }

    @Test
    public void reopensAfterTheServerClosesTheSocket() throws Exception {
        ServerSide first = expectSocket();
        ServerSide second = expectSocket();
        FakeLink link = open();

        first.socket().close(1001, "restarting");
        assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_DEVICE_OFFLINE);
        assertTrue(link.closed.await(WAIT_S, TimeUnit.SECONDS));
        expectPhase(Phase.PHASE_OPENING);
        expectPhase(Phase.PHASE_OPEN);

        second.socket().send(ByteString.of((byte) 9));
        assertArrayEquals(new byte[]{9}, nextLink().written.await(1));
    }

    @Test
    public void keepsRetryingWhileTheServerIsGone() throws Exception {
        expectSocket();
        open();

        server.close();
        assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_DEVICE_OFFLINE);
        expectPhase(Phase.PHASE_OPENING);
        assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_DEVICE_OFFLINE);
    }

    @Test
    public void leavesTheOldNetworkAtOnce() throws Exception {
        expectSocket();
        ServerSide second = expectSocket();
        FakeLink first = open();

        control.execute(tunnel::networkChanged);
        assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_DEVICE_OFFLINE);
        assertTrue(first.closed.await(WAIT_S, TimeUnit.SECONDS));
        control.execute(tunnel::retryNow);
        expectPhase(Phase.PHASE_OPENING);
        expectPhase(Phase.PHASE_OPEN);
        nextLink().incoming.add(new byte[]{4});
        assertArrayEquals(new byte[]{4}, second.received.await(1));

        control.execute(() -> tunnel.stop("stop"));
        expectPhase(Phase.PHASE_CLOSED);
        control.execute(tunnel::networkChanged);
        assertNull(states.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void connectsAgainWhenAnotherPathIsChosen() throws Exception {
        expectSocket();
        expectSocket();
        FakeLink first = open();
        assertEquals(TunnelTransport.TUNNEL_TRANSPORT_WEBSOCKET, transports.take());

        control.execute(() -> tunnel.start("again", TunnelTransport.TUNNEL_TRANSPORT_WEBSOCKET, answers::add));
        assertEquals(Response.ResultCase.OK, nextAnswer().getResultCase());
        assertNull("the same choice changes nothing", states.poll(200, TimeUnit.MILLISECONDS));

        control.execute(() -> tunnel.start("other", TunnelTransport.TUNNEL_TRANSPORT_AUTO, answers::add));
        assertEquals(TunnelTransport.TUNNEL_TRANSPORT_AUTO, expectPhase(Phase.PHASE_OPENING).getTransport());
        expectPhase(Phase.PHASE_OPEN);
        assertEquals(Response.ResultCase.OK, nextAnswer().getResultCase());
        assertTrue(first.closed.await(WAIT_S, TimeUnit.SECONDS));
        assertEquals(TunnelTransport.TUNNEL_TRANSPORT_AUTO, transports.take());
    }

    @Test
    public void doesNotFightAConnectionThatReplacedIt() throws Exception {
        ServerSide remote = expectSocket();
        open();

        remote.socket().close(CloseCodes.REPLACED, "replaced");
        assertFailure(Phase.PHASE_FAILED, ErrorCode.ERROR_CODE_INVALID_STATE);
        assertNull(states.poll(400, TimeUnit.MILLISECONDS));
    }

    @Test
    public void stopWhileTheDeviceOpensReleasesItAndMakesNoSocket() throws Exception {
        deviceOpens = false;
        start();
        expectPhase(Phase.PHASE_OPENING);
        FakeLink link = nextLink();
        assertTrue(link.opening.await(WAIT_S, TimeUnit.SECONDS));

        assertStopsCleanly(link);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void stopWhileTheServerDoesNotAnswerReleasesTheDevice() throws Exception {
        server.enqueue(new MockResponse.Builder().headersDelay(1, TimeUnit.MINUTES).build());
        start();
        expectPhase(Phase.PHASE_OPENING);
        assertNotNull(server.takeRequest(WAIT_S, TimeUnit.SECONDS));

        assertStopsCleanly(nextLink());
    }

    @Test
    public void reportsADeviceThatIsTooSlow() throws Exception {
        ServerSide remote = expectSocket();
        FakeLink link = open();
        link.writable = new CountDownLatch(1);

        byte[] data = numbered(TunnelAttempt.MAX_WAITING_BYTES + 100_000, 3);
        for (int i = 0; i < data.length; i += 1_000) {
            remote.socket().send(ByteString.of(data, i, Math.min(1_000, data.length - i)));
        }
        assertDataLossReported();
    }

    @Test
    public void reportsANetworkThatIsTooSlow() throws Exception {
        ServerSide remote = expectSocket();
        remote.readable = new CountDownLatch(1);
        FakeLink link = open();

        link.endless = true;
        link.incoming.add(new byte[4096]);
        assertDataLossReported();
        remote.readable.countDown();
    }

    private void assertDataLossReported() throws InterruptedException {
        TunnelState state = assertFailure(Phase.PHASE_RETRYING, ErrorCode.ERROR_CODE_INTERNAL);
        assertTrue(state.getError().getMessage(), state.getError().getMessage().contains("some data was lost"));
    }

    private void assertStopsCleanly(FakeLink link) throws InterruptedException {
        control.execute(() -> tunnel.stop("stop"));
        expectPhase(Phase.PHASE_CLOSED);
        assertEquals(ErrorCode.ERROR_CODE_INVALID_STATE, nextAnswer().getError().getCode());
        assertTrue(link.closed.await(WAIT_S, TimeUnit.SECONDS));
        assertTrue(tunnel.lastAttempt().awaitRelease(WAIT_S * 1_000));
        assertNull(states.poll(400, TimeUnit.MILLISECONDS));
    }

    private void start() {
        control.execute(() -> tunnel.start("start", TunnelTransport.TUNNEL_TRANSPORT_UNSPECIFIED, answers::add));
    }

    private FakeLink open() throws InterruptedException {
        start();
        expectPhase(Phase.PHASE_OPENING);
        expectPhase(Phase.PHASE_OPEN);
        assertEquals(Response.ResultCase.OK, nextAnswer().getResultCase());
        return nextLink();
    }

    private TunnelState assertFailure(Phase phase, ErrorCode code) throws InterruptedException {
        TunnelState state = expectPhase(phase);
        assertEquals(code, state.getError().getCode());
        return state;
    }

    private TunnelState expectPhase(Phase phase) throws InterruptedException {
        TunnelState state = states.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull("no change to " + phase, state);
        assertEquals(phase, state.getPhase());
        return state;
    }

    private Response nextAnswer() throws InterruptedException {
        Response answer = answers.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull(answer);
        return answer;
    }

    private FakeLink nextLink() throws InterruptedException {
        FakeLink link = links.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull(link);
        return link;
    }

    private ServerSide expectSocket() {
        ServerSide side = new ServerSide();
        server.enqueue(new MockResponse.Builder().webSocketUpgrade(side).build());
        return side;
    }

    private static byte[] numbered(int length, int step) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) bytes[i] = (byte) (i * step + i / 256);
        return bytes;
    }

    /** One thread like the real control thread, but its timers run ten times faster. */
    private final class FastScheduler implements Scheduler {
        @Override
        public void post(Runnable work) {
            control.execute(work);
        }

        @Override
        public Task after(long delayMs, Runnable work) {
            ScheduledFuture<?> timer = control.schedule(work, delayMs / 10, TimeUnit.MILLISECONDS);
            return () -> timer.cancel(false);
        }
    }

    private static final class Received {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        synchronized void add(byte[] chunk) {
            bytes.write(chunk, 0, chunk.length);
            notifyAll();
        }

        synchronized byte[] await(int count) throws InterruptedException {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S);
            for (long left; bytes.size() < count && (left = (end - System.nanoTime()) / 1_000_000) > 0; ) wait(left);
            return bytes.toByteArray();
        }
    }

    private static final class ServerSide extends WebSocketListener {
        final Received received = new Received();
        volatile CountDownLatch readable = new CountDownLatch(0);
        private final BlockingQueue<WebSocket> opened = new LinkedBlockingQueue<>();
        private WebSocket socket;

        WebSocket socket() throws InterruptedException {
            if (socket == null) socket = opened.poll(WAIT_S, TimeUnit.SECONDS);
            assertNotNull(socket);
            return socket;
        }

        @Override
        public void onOpen(WebSocket ws, okhttp3.Response response) {
            opened.add(ws);
        }

        @Override
        public void onMessage(WebSocket ws, ByteString bytes) {
            try {
                readable.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            received.add(bytes.toByteArray());
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(code, null);
        }
    }

    private static final class FakeLink implements SerialLink {
        private static final byte[] END = new byte[0];

        final BlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
        final Received written = new Received();
        final CountDownLatch opening = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        volatile CountDownLatch writable = new CountDownLatch(0);
        /** Repeats the incoming data without a pause. */
        volatile boolean endless;
        private final boolean opens;

        FakeLink(boolean opens) {
            this.opens = opens;
        }

        @Override
        public void open() throws LinkException {
            opening.countDown();
            if (opens) return;
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND, "closed while opening");
        }

        @Override
        public int read(byte[] buffer) throws IOException {
            try {
                byte[] chunk = incoming.take();
                if (chunk == END) return -1;
                System.arraycopy(chunk, 0, buffer, 0, chunk.length);
                if (endless) incoming.add(chunk);
                return chunk.length;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override
        public void write(byte[] bytes) throws IOException {
            try {
                writable.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            written.add(bytes);
        }

        @Override
        public void close() {
            closed.countDown();
            writable.countDown();
            incoming.add(END);
        }
    }
}
