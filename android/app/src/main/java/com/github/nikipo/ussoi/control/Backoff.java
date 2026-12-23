package com.github.nikipo.ussoi.control;

import java.util.function.DoubleSupplier;

/** Growing delays with jitter, so that many phones do not return at the same moment. */
public final class Backoff {

    private final long minMs;
    private final long maxMs;
    private final DoubleSupplier random;
    private int attempts;

    /** @param random gives values from 0 to 1 */
    public Backoff(long minMs, long maxMs, DoubleSupplier random) {
        this.minMs = minMs;
        this.maxMs = maxMs;
        this.random = random;
    }

    /** Between half and all of a ceiling that doubles each time, from {@code minMs} to {@code maxMs}. */
    public long next() {
        long ceiling = Math.min(maxMs, minMs * 2 << Math.min(attempts++, 20));
        return ceiling / 2 + Math.round(random.getAsDouble() * (ceiling - ceiling / 2));
    }

    public void reset() {
        attempts = 0;
    }
}
