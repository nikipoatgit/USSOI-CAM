package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PaceTest {

    @Test
    public void givesWayQuicklyAndComesBack() {
        Pace pace = new Pace(0);
        for (int i = 1; i <= 20; i++) pace.tick(i * 500, false);
        pace.sent(10_000, 1_000_000);
        pace.tick(10_500, true);
        // A quarter of the 2 MB/s that really went out, not of the limit.
        assertEquals(200, pace.sent(20_000, 100_000), 1);
        for (int i = 0; i < 5; i++) pace.tick(20_500 + i * 500, true);
        assertEquals(1000, pace.sent(40_000, (int) Pace.SLOWEST), 1);
        for (int i = 0; i < 20; i++) pace.tick(50_000 + i * 500, false);
        assertTrue(pace.sent(70_000, 1_000_000) < 20);
    }
}
