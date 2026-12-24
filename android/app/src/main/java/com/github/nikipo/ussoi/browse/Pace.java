package com.github.nikipo.ussoi.browse;

/** How fast a download may send. It starts gently, and gives way quickly while the link is slow. */
final class Pace {

    static final double SLOWEST = 64 * 1024;
    private static final double START = 1024 * 1024;
    private static final double FASTEST = 64 * 1024 * 1024;

    private double bytesPerS = START;
    private long sent;
    private long tickAtMs;
    private double nextAtMs;

    Pace(long nowMs) {
        tickAtMs = nowMs;
        nextAtMs = nowMs;
    }

    /** Called about twice a second. */
    synchronized void tick(long nowMs, boolean slowLink) {
        double seconds = Math.max(0.1, (nowMs - tickAtMs) / 1000.0);
        // The limit may be far above what really went out.
        if (slowLink) bytesPerS = Math.max(SLOWEST, Math.min(bytesPerS, sent / seconds) / 4);
        else bytesPerS = Math.min(FASTEST, bytesPerS * 1.5);
        sent = 0;
        tickAtMs = nowMs;
    }

    /** Milliseconds to wait before the next bytes. */
    synchronized long sent(long nowMs, int bytes) {
        sent += bytes;
        nextAtMs = Math.max(nextAtMs, nowMs) + bytes * 1000 / bytesPerS;
        return (long) (nextAtMs - nowMs);
    }
}
