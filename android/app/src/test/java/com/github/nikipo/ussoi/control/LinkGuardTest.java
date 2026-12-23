package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LinkGuardTest {

    private static final long NEVER = Long.MAX_VALUE;

    private final LinkGuard guard = new LinkGuard();
    private long now = 1_000;
    private long answerAt = NEVER;
    private int probe;
    private int share = 100;

    /** Runs the guard for some seconds on a link with this delay. */
    private void run(int seconds, long delayMs) {
        for (int i = 0; i < seconds * 1_000 / LinkGuard.TICK_MS; i++) {
            if (guard.wantsProbe()) {
                probe = guard.nextProbe(now);
                answerAt = delayMs == NEVER ? NEVER : now + delayMs;
            }
            now += LinkGuard.TICK_MS;
            if (answerAt <= now) {
                guard.answered(probe, answerAt);
                answerAt = NEVER;
            }
            share = guard.update(now, true);
        }
    }

    @Test
    public void leavesVideoAloneOnASteadyLinkEvenIfItIsSlow() {
        run(30, 550);
        assertEquals(100, share);
    }

    @Test
    public void ignoresOneLateAnswer() {
        run(5, 50);
        run(1, 700);
        run(5, 50);
        assertEquals(100, share);
    }

    @Test
    public void lowersVideoStepByStepAndPausesItOnlyAsTheLastResort() {
        run(5, 50);
        run(2, 500);
        assertEquals(60, share);
        run(2, 500);
        assertEquals(35, share);
        run(4, 500);
        assertEquals(10, share);
        run(5, 500);
        assertEquals(0, share);
    }

    @Test
    public void pausesWithinSecondsWhenNothingComesBack() {
        run(5, 50);
        run(3, NEVER);
        assertEquals(10, share);
        run(5, NEVER);
        assertEquals(0, share);
    }

    @Test
    public void bringsVideoBackGradually() {
        run(5, 50);
        run(14, 500);
        assertEquals(0, share);
        run(7, 50);
        assertEquals(10, share);
        run(30, 50);
        assertEquals(100, share);
    }

    @Test
    public void waitsLongerAfterATooEarlyStepUp() {
        run(5, 50);
        run(14, 500);
        run(7, 50);
        assertEquals(10, share);
        run(5, 500);
        assertEquals(0, share);
        run(9, 50);
        assertEquals(0, share);
        run(3, 50);
        assertEquals(10, share);
    }

    @Test
    public void doesNothingUntilTheServerHasAnswered() {
        run(20, NEVER);
        assertEquals(100, share);
    }

    @Test
    public void keepsVideoPausedAcrossAReconnectAndStartsFreshWithANewStream() {
        run(5, 50);
        run(10, NEVER);
        guard.connected();
        run(3, NEVER);
        assertEquals(0, share);
        assertEquals(100, guard.update(now, false));
    }

    @Test
    public void sendsOneProbeAtATimeAndIgnoresOldAnswers() {
        int old = guard.nextProbe(0);
        assertFalse(guard.wantsProbe());
        guard.connected();
        int current = guard.nextProbe(100);
        guard.answered(old, 120);
        assertFalse(guard.wantsProbe());
        guard.answered(current, 150);
        assertTrue(guard.wantsProbe());
        assertEquals(50, guard.delayMs(200));
    }
}
