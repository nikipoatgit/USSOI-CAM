package com.github.nikipo.ussoi.tunnel;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Chunks waiting for a slow writer, limited by their total size. {@link TunnelAttempt} keeps bytes for the serial
 * device in it, and the remote shell keeps its input in it. Safe to use from any thread.
 */
public final class ByteQueue {

    private final int maxBytes;
    private final Deque<byte[]> chunks = new ArrayDeque<>();
    /** Total size of the waiting chunks. */
    private int bytes;
    private boolean closed;

    /** @param maxBytes most bytes that may wait at the same time */
    public ByteQueue(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    /**
     * Adds a chunk and never waits. The queue keeps the array, so the caller must not change it afterwards.
     *
     * @return false if there is no room: the chunk was not taken, and the caller must end the connection. True also
     * once the queue is closed; the chunk is then thrown away.
     */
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

    /** Throws away what still waits and wakes {@link #take}. The queue cannot be opened again. */
    public synchronized void close() {
        closed = true;
        chunks.clear();
        notifyAll();
    }
}
