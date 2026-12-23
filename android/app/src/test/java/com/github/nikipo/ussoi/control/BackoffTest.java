package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BackoffTest {

    @Test
    public void staysWithinItsLimitsForever() {
        for (double random : new double[]{0, 0.5, 1}) {
            Backoff backoff = new Backoff(1_000, 30_000, () -> random);
            for (int i = 0; i < 1_000; i++) {
                long delay = backoff.next();
                assertTrue(delay >= 1_000 && delay <= 30_000);
            }
            if (random == 1) assertEquals(30_000, backoff.next());
        }
    }
}
