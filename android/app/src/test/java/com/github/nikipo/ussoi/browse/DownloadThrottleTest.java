package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DownloadThrottleTest {

    @Test
    public void givesWayQuicklyAndComesBack() {
        DownloadThrottle throttle = new DownloadThrottle(0);
        for (int i = 1; i <= 20; i++) throttle.tick(i * 500, false);
        throttle.sent(10_000, 1_000_000);
        throttle.tick(10_500, true);
        // A quarter of the 2 MB/s that really went out, not of the limit.
        assertEquals(200, throttle.sent(20_000, 100_000), 1);
        for (int i = 0; i < 5; i++) throttle.tick(20_500 + i * 500, true);
        assertEquals(1000, throttle.sent(40_000, (int) DownloadThrottle.SLOWEST), 1);
        for (int i = 0; i < 20; i++) throttle.tick(50_000 + i * 500, false);
        assertTrue(throttle.sent(70_000, 1_000_000) < 20);
    }
}
