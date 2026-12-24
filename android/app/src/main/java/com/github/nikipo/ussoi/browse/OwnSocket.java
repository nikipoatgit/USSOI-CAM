package com.github.nikipo.ussoi.browse;

import com.github.nikipo.ussoi.network.ServerSocket;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import okio.ByteString;

/** A socket for one thread that waits until it is open, and before each message until little is queued. */
final class OwnSocket implements ServerSocket.Listener {

    /** Shorter than the server waits for the answer. */
    private static final long OPEN_LIMIT_MS = 7_000;
    private static final long LOOK_MS = 10;

    private final Consumer<ByteString> onMessage;
    private final Runnable onEnd;
    private final CountDownLatch decided = new CountDownLatch(1);
    private volatile boolean opened;
    private volatile boolean over;
    private ServerSocket socket;

    /** Both are called on foreign threads. @param onEnd the socket or this side ended it, maybe more than once */
    OwnSocket(Consumer<ByteString> onMessage, Runnable onEnd) {
        this.onMessage = onMessage;
        this.onEnd = onEnd;
    }

    void open(Function<ServerSocket.Listener, ServerSocket> connector) throws IOException, InterruptedException {
        if (over) throw lost();
        socket = connector.apply(this);
        decided.await(OPEN_LIMIT_MS, TimeUnit.MILLISECONDS);
        if (!opened || over) throw new IOException("The phone could not open the connection.");
    }

    void send(ByteString message, int maxQueued) throws IOException, InterruptedException {
        while (!over && socket.queuedBytes() > maxQueued) Thread.sleep(LOOK_MS);
        if (over || !socket.send(message)) throw lost();
    }

    /** Waits until Android has taken everything. */
    void drain() throws InterruptedException {
        while (!over && socket.queuedBytes() > 0) Thread.sleep(LOOK_MS);
    }

    boolean isOver() {
        return over;
    }

    /** From any thread. The waiting thread sees it within a moment. */
    void end() {
        over = true;
        decided.countDown();
        onEnd.run();
    }

    /** @param complete false to drop what is still queued */
    void release(boolean complete) {
        over = true;
        if (socket == null) return;
        if (complete) socket.close();
        else socket.abort();
    }

    private static IOException lost() {
        return new IOException("The connection was lost.");
    }

    @Override
    public void onOpen() {
        opened = true;
        decided.countDown();
    }

    @Override
    public void onMessage(ByteString bytes) {
        onMessage.accept(bytes);
    }

    @Override
    public void onEnd(int code, String reason) {
        end();
    }
}
