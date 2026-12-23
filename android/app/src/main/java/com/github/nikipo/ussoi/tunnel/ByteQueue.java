package com.github.nikipo.ussoi.tunnel;

import java.util.ArrayDeque;
import java.util.Deque;

/** Chunks waiting for a slow writer, limited by their total size. */
public final class ByteQueue {

    private final int maxBytes;
    private final Deque<byte[]> chunks = new ArrayDeque<>();
    private int bytes;
    private boolean closed;

    public ByteQueue(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    /** False if there is no room: the chunk was not taken, and the caller must end the connection. */
    public synchronized boolean offer(byte[] chunk) {
        if (closed) return true;
        if (bytes + chunk.length > maxBytes) return false;
        chunks.add(chunk);
        bytes += chunk.length;
        notifyAll();
        return true;
    }

    /** Waits for a chunk. Null once the queue is closed. */
    public synchronized byte[] take() throws InterruptedException {
        while (chunks.isEmpty() && !closed) wait();
        if (closed) return null;
        byte[] chunk = chunks.poll();
        bytes -= chunk.length;
        return chunk;
    }

    public synchronized void close() {
        closed = true;
        chunks.clear();
        notifyAll();
    }
}
