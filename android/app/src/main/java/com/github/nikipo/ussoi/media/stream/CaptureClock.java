package com.github.nikipo.ussoi.media.stream;

/** Turns camera timestamps into wall-clock time. */
final class CaptureClock {
    private CaptureClock() {
    }

    /**
     * Returns when a frame was captured.
     * Cameras stamp frames with either the monotonic or the boot clock, depending on the phone. A frame is always a
     * little older than now, so the closer clock is the one that was used.
     * @param frameNs timestamp of the frame in nanoseconds
     * @param monotonicNowNs the monotonic clock now, {@code System.nanoTime()}
     * @param bootNowNs the boot clock now, {@code SystemClock.elapsedRealtimeNanos()}
     * @param epochNowMs the wall clock now
     * @return capture time in epoch milliseconds
     */
    static long epochMs(long frameNs, long monotonicNowNs, long bootNowNs, long epochNowMs) {
        long monotonicAge = Math.abs(monotonicNowNs - frameNs);
        long bootAge = Math.abs(bootNowNs - frameNs);
        return epochNowMs - Math.min(monotonicAge, bootAge) / 1_000_000;
    }
}
