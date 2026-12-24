package com.github.nikipo.ussoi.shell;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerSocket;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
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
import ussoi.v1.ShellMessage;
import ussoi.v1.ShellSize;

/** A real socket on this computer; only the shell itself is a fake. */
public class ShellManagerTest {

    private static final int WAIT_S = 5;

    @Rule
    public final Timeout timeout = Timeout.seconds(20);

    private final MockWebServer server = new MockWebServer();
    private final OkHttpClient client = new OkHttpClient.Builder()
            .socketFactory(new LowPrioritySocketFactory()).build();
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final BlockingQueue<Response> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<Boolean> changes = new LinkedBlockingQueue<>();
    private final BlockingQueue<FakeTerminal> terminals = new LinkedBlockingQueue<>();
    private volatile boolean allowed = true;
    private volatile boolean starts = true;
    private ShellManager shell;

    @Before
    public void setUp() throws IOException {
        server.start();
        ServerAddress address = ServerAddress.parse(server.url("/").toString());
        shell = new ShellManager(new Direct(), () -> allowed, () -> {
            if (!starts) throw new IOException("No shell here.");
            FakeTerminal terminal = new FakeTerminal();
            terminals.add(terminal);
            return terminal;
        }, (id, events) -> new ServerSocket(client, address.shellUrl(id), "secret", events), () -> changes.add(shell.isOpen()));
    }

    @After
    public void tearDown() {
        control.execute(shell::close);
        control.shutdown();
        client.dispatcher().executorService().shutdown();
        server.close();
    }

    @Test
    public void refusesWhileTheUserHasNotAllowedIt() throws Exception {
        allowed = false;
        open("s1");
        assertEquals(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, answer().getError().getCode());
        assertTrue(terminals.isEmpty());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void carriesBothWaysAndTellsTheExitCode() throws Exception {
        Remote remote = expectSocket();
        open("s1");
        assertTrue(answer().hasOk());
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        RecordedRequest request = server.takeRequest();
        assertEquals("/ws/device/shell?shellId=s1", request.getTarget());
        assertEquals("Bearer secret", request.getHeaders().get("Authorization"));

        FakeTerminal terminal = terminal();
        remote.send(ShellMessage.newBuilder().setSize(ShellSize.newBuilder().setColumns(100).setRows(30)));
        remote.send(ShellMessage.newBuilder().setData(com.google.protobuf.ByteString.copyFromUtf8("ls\r")));
        assertArrayEquals("ls\r".getBytes(), terminal.typed.poll(WAIT_S, TimeUnit.SECONDS));
        assertEquals("100x30", terminal.size);
        terminal.output.add("DCIM".getBytes());
        assertEquals("DCIM", remote.next().getData().toStringUtf8());

        terminal.exit(3);
        ShellMessage last = remote.next();
        assertTrue(last.hasExit());
        assertEquals(3, last.getExit().getCode());
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertTrue(terminal.closed.await(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void endsWithTheSocket() throws Exception {
        Remote remote = expectSocket();
        FakeTerminal terminal = opened();
        remote.socket.poll(WAIT_S, TimeUnit.SECONDS).close(1000, "The browser left.");
        assertTrue(terminal.closed.await(WAIT_S, TimeUnit.SECONDS));
        assertTrue(terminal.killed);
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void endsWhenTheUserTurnsItOff() throws Exception {
        expectSocket();
        FakeTerminal terminal = opened();
        control.execute(() -> shell.check(false));
        assertFalse(terminal.closed.await(300, TimeUnit.MILLISECONDS));
        allowed = false;
        control.execute(() -> shell.check(false));
        assertTrue(terminal.closed.await(WAIT_S, TimeUnit.SECONDS));
        assertTrue(terminal.killed);
    }

    @Test
    public void aNewOneReplacesTheOld() throws Exception {
        expectSocket();
        expectSocket();
        FakeTerminal first = opened();
        open("s2");
        assertTrue(answer().hasOk());
        assertTrue(first.closed.await(WAIT_S, TimeUnit.SECONDS));
        assertEquals(false, changes.poll(WAIT_S, TimeUnit.SECONDS));
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
    }

    @Test
    public void answersWhenItCannotStartOrConnect() throws Exception {
        starts = false;
        open("s1");
        assertEquals("No shell here.", answer().getError().getMessage());
        starts = true;
        server.enqueue(new MockResponse.Builder().code(500).build());
        open("s2");
        assertTrue(answer().hasError());
        assertTrue(terminal().closed.await(WAIT_S, TimeUnit.SECONDS));
        assertTrue(changes.isEmpty());
    }

    @Test
    public void findsTheSessionOfAProcess() {
        assertEquals(812, ShellProcess.sessionIn("900 (my (odd) name) S 812 900 812 34816 900 0"));
        assertEquals(-1, ShellProcess.sessionIn(null));
        assertTrue(ShellProcess.contains("A=1\0M=xy\0".getBytes(), "M=xy".getBytes()));
        assertFalse(ShellProcess.contains("A=1\0M=x".getBytes(), "M=xy".getBytes()));
    }

    private FakeTerminal opened() throws Exception {
        open("s1");
        assertTrue(answer().hasOk());
        assertEquals(true, changes.poll(WAIT_S, TimeUnit.SECONDS));
        return terminal();
    }

    private void open(String id) {
        control.execute(() -> shell.open(id, answers::add));
    }

    private Response answer() throws InterruptedException {
        Response answer = answers.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull(answer);
        return answer;
    }

    private FakeTerminal terminal() throws InterruptedException {
        FakeTerminal terminal = terminals.poll(WAIT_S, TimeUnit.SECONDS);
        assertNotNull(terminal);
        return terminal;
    }

    private Remote expectSocket() {
        Remote remote = new Remote();
        server.enqueue(new MockResponse.Builder().webSocketUpgrade(remote).build());
        return remote;
    }

    private final class Direct implements Scheduler {
        @Override
        public void post(Runnable work) {
            control.execute(work);
        }

        @Override
        public Task after(long delayMs, Runnable work) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class Remote extends WebSocketListener {
        final BlockingQueue<WebSocket> socket = new LinkedBlockingQueue<>();
        final BlockingQueue<ByteString> received = new LinkedBlockingQueue<>();

        @Override
        public void onOpen(WebSocket ws, okhttp3.Response response) {
            socket.add(ws);
        }

        @Override
        public void onMessage(WebSocket ws, ByteString bytes) {
            received.add(bytes);
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
        }

        void send(ShellMessage.Builder message) throws InterruptedException {
            WebSocket ws = socket.poll(WAIT_S, TimeUnit.SECONDS);
            assertNotNull(ws);
            ws.send(ByteString.of(message.build().toByteArray()));
            socket.add(ws);
        }

        ShellMessage next() throws Exception {
            ByteString bytes = received.poll(WAIT_S, TimeUnit.SECONDS);
            assertNotNull(bytes);
            return ShellMessage.parseFrom(bytes.toByteArray());
        }
    }

    private static final class FakeTerminal implements Terminal {
        final BlockingQueue<byte[]> output = new LinkedBlockingQueue<>();
        final BlockingQueue<byte[]> typed = new LinkedBlockingQueue<>();
        final CountDownLatch ended = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        volatile String size;
        volatile boolean killed;
        private volatile int code = -9;

        void exit(int exitCode) {
            code = exitCode;
            ended.countDown();
        }

        @Override
        public int read(byte[] buffer) throws IOException {
            try {
                byte[] next = output.poll(20, TimeUnit.MILLISECONDS);
                if (next == null) return ended.getCount() == 0 ? -1 : 0;
                System.arraycopy(next, 0, buffer, 0, next.length);
                return next.length;
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override
        public void write(byte[] bytes) {
            typed.add(bytes);
        }

        @Override
        public void resize(int columns, int rows) {
            size = columns + "x" + rows;
        }

        @Override
        public int waitFor() {
            try {
                ended.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return code;
        }

        @Override
        public void kill() {
            killed = true;
            ended.countDown();
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }
}
