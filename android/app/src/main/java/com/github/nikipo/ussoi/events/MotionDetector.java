package com.github.nikipo.ussoi.events;

/**
 * Tells from the accelerometer when a phone that lay still is moved. It follows gravity slowly, so that only a change
 * counts and not how the phone lies.
 */
final class MotionDetector {

    /** The phone must lie still for this long before a movement counts again. */
    static final long STILL_MS = 60_000;
    /** Above the noise of cheap sensors, below a phone that is picked up gently. In m/s². */
    private static final double MOVING = 1.0;
    /** Two readings in this time, so that one wrong reading or a knock on the table is not enough. */
    private static final long CONFIRM_MS = 1_000;
    /** How much of the way to a new reading gravity goes. */
    private static final double FOLLOW = 0.1;

    private double x;
    private double y;
    private double z;
    private boolean started;
    private long suspectedAt = Long.MIN_VALUE / 2;
    private long movedAt = Long.MIN_VALUE / 2;

    /**
     * Takes one reading with gravity, in m/s².
     *
     * @param nowMs time of a clock that only goes forward
     * @return true when a movement begins
     */
    boolean add(long nowMs, double ax, double ay, double az) {
        if (!started) {
            started = true;
            x = ax;
            y = ay;
            z = az;
            return false;
        }
        double change = Math.sqrt((ax - x) * (ax - x) + (ay - y) * (ay - y) + (az - z) * (az - z));
        x += (ax - x) * FOLLOW;
        y += (ay - y) * FOLLOW;
        z += (az - z) * FOLLOW;
        if (change < MOVING) return false;
        boolean confirmed = nowMs - suspectedAt <= CONFIRM_MS;
        suspectedAt = nowMs;
        if (!confirmed) return false;
        boolean begins = nowMs - movedAt >= STILL_MS;
        movedAt = nowMs;
        return begins;
    }
}
