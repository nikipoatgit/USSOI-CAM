package ussoi;

import ussoi.auth.TestFrames;
import ussoi.v1.Envelope;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** A fake phone, browser or serial tool. */
final class TestSocket implements WebSocket.Listener {
    private final BlockingQueue<byte[]> messages = new LinkedBlockingQueue<>();
    private final CompletableFuture<Integer> closeCode = new CompletableFuture<>();
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
    /** Everything that came, also what await skipped. */
    private final ByteArrayOutputStream all = new ByteArrayOutputStream();
    private WebSocket socket;
    /** Encrypts what this side sends and opens what it gets, or {@code null}. */
    private TestFrames frames;

    static TestSocket open(HttpClient client, String uri, String... headers) {
        TestSocket test = new TestSocket();
        WebSocket.Builder builder = client.newWebSocketBuilder();
        for (int i = 0; i < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
        test.socket = builder.buildAsync(URI.create(uri), test).join();
        return test;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
        byte[] part = new byte[data.remaining()];
        data.get(part);
        partial.writeBytes(part);
        if (last) {
            all.writeBytes(partial.toByteArray());
            messages.add(partial.toByteArray());
            partial.reset();
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        closeCode.complete(code);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        closeCode.completeExceptionally(error);
    }

    TestSocket with(TestFrames frames) {
        this.frames = frames;
        return this;
    }

    void send(Envelope.Builder envelope) {
        sendBytes(envelope.setProtocolVersion(Version.PROTOCOL).build().toByteArray());
    }

    void sendBytes(byte[] bytes) {
        try {
            socket.sendBinary(ByteBuffer.wrap(frames == null ? bytes : frames.seal(bytes)), true).join();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    byte[] nextBytes() throws Exception {
        byte[] bytes = messages.poll(5, TimeUnit.SECONDS);
        if (bytes == null) throw new AssertionError("no message within 5 s");
        return frames == null ? bytes : frames.open(bytes);
    }

    /** Skips messages until one matches. */
    Envelope await(Predicate<Envelope> wanted, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (true) {
            byte[] bytes = messages.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (bytes == null) throw new AssertionError("expected message did not arrive");
            Envelope envelope = Envelope.parseFrom(bytes);
            if (wanted.test(envelope)) return envelope;
        }
    }

    Envelope await(Envelope.BodyCase body) throws Exception {
        return await(e -> e.getBodyCase() == body, 5);
    }

    boolean received(String text) {
        return all.toString(StandardCharsets.ISO_8859_1).contains(text);
    }

    boolean silentFor(int millis) throws InterruptedException {
        return messages.poll(millis, TimeUnit.MILLISECONDS) == null;
    }

    int closeCode() throws Exception {
        return closeCode.get(5, TimeUnit.SECONDS);
    }

    void close() {
        socket.sendClose(1000, "").join();
    }
}
