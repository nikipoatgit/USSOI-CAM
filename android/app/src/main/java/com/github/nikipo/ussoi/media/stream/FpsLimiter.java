package com.github.nikipo.ussoi.media.stream;

/** Drops frames down to a target rate, evenly, even when the source rate is not a multiple of it. */
final class FpsLimiter {
    private final long intervalNs;
    private long nextNs = Long.MIN_VALUE;

    FpsLimiter(int fps) {
        intervalNs = 1_000_000_000L / fps;
    }

    boolean accept(long timestampNs) {
        // A quarter interval of tolerance, so camera jitter does not drop frames at equal rates.
        if (nextNs != Long.MIN_VALUE && timestampNs < nextNs - intervalNs / 4) return false;
        boolean fellBehind = nextNs == Long.MIN_VALUE || timestampNs - nextNs > intervalNs;
        nextNs = (fellBehind ? timestampNs : nextNs) + intervalNs;
        return true;
    }
}
