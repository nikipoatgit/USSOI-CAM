package com.github.nikipo.ussoi.media.stream;

/**
 * Drops frames down to a target rate, evenly, even when the source rate is not a multiple of it.
 * Not thread-safe: one thread calls it.
 */
final class FpsLimiter {
    private final long intervalNs;
    /** When the next frame is due, on the clock of the frames. {@code MIN_VALUE} before the first frame. */
    private long nextNs = Long.MIN_VALUE;

    FpsLimiter(int fps) {
        intervalNs = 1_000_000_000L / fps;
    }

    /**
     * Decides about one frame. Call it once for each frame, in order.
     * @param timestampNs timestamp of the frame in nanoseconds
     * @return true to use the frame, false to drop it
     */
    boolean accept(long timestampNs) {
        // Another camera may use another clock. Its frames must not wait until the old clock's time is reached.
        boolean restart = nextNs == Long.MIN_VALUE || nextNs - timestampNs > 2 * intervalNs;
        // A quarter interval of tolerance, so camera jitter does not drop frames at equal rates.
        if (!restart && timestampNs < nextNs - intervalNs / 4) return false;
        boolean fellBehind = restart || timestampNs - nextNs > intervalNs;
        nextNs = (fellBehind ? timestampNs : nextNs) + intervalNs;
        return true;
    }
}
