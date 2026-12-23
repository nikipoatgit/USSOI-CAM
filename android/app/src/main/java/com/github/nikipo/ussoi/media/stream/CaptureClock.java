package com.github.nikipo.ussoi.media.stream;

/** Turns camera timestamps into wall-clock time. */
final class CaptureClock {
    private CaptureClock() {
    }

    /**
     * Cameras stamp frames with either the monotonic or the boot clock, depending on the phone. A frame
     * is always a little older than now, so the closer clock is the one that was used.
     */
    static long epochMs(long frameNs, long monotonicNowNs, long bootNowNs, long epochNowMs) {
        long monotonicAge = Math.abs(monotonicNowNs - frameNs);
        long bootAge = Math.abs(bootNowNs - frameNs);
        return epochNowMs - Math.min(monotonicAge, bootAge) / 1_000_000;
    }
}
