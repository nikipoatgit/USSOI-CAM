package com.github.nikipo.ussoi.browse;

/**
 * How fast a download may send. It starts gently, and gives way quickly while the link is slow.
 * One for each download. The control thread calls {@link #tick}, the thread of the download calls {@link #sent}. All
 * times come from the same clock, in milliseconds.
 */
final class DownloadThrottle {

    /** Bytes per second, as the other limits. A download never stops completely. */
    static final double SLOWEST = 64 * 1024;
    private static final double START = 1024 * 1024;
    private static final double FASTEST = 64 * 1024 * 1024;

    private double bytesPerS = START;
    /** Bytes since the last tick. */
    private long sent;
    private long tickAtMs;
    /** When the next bytes may go. */
    private double nextAtMs;

    DownloadThrottle(long nowMs) {
        tickAtMs = nowMs;
        nextAtMs = nowMs;
    }

    /**
     * Sets the speed for the next moment. Called about twice a second.
     * A slow link cuts it to a quarter, otherwise it grows by half.
     *
     * @param slowLink whether something more urgent waits for the network
     */
    synchronized void tick(long nowMs, boolean slowLink) {
        double seconds = Math.max(0.1, (nowMs - tickAtMs) / 1000.0);
        // The limit may be far above what really went out.
        if (slowLink) bytesPerS = Math.max(SLOWEST, Math.min(bytesPerS, sent / seconds) / 4);
        else bytesPerS = Math.min(FASTEST, bytesPerS * 1.5);
        sent = 0;
        tickAtMs = nowMs;
    }

    /**
     * Counts bytes that were handed to the socket.
     *
     * @return milliseconds to wait before the next bytes
     */
    synchronized long sent(long nowMs, int bytes) {
        sent += bytes;
        nextAtMs = Math.max(nextAtMs, nowMs) + bytes * 1000 / bytesPerS;
        return (long) (nextAtMs - nowMs);
    }
}
