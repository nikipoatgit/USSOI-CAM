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
    public void bringsVideoBackWhenTheLinkItselfBecameSlower() {
        run(5, 60);
        run(14, 400);
        assertEquals(0, share);
        run(60, 400);
        assertEquals(100, share);
        run(60, 400);
        assertEquals(100, share);
    }

    @Test
    public void worksOnALinkThatIsAlwaysVerySlow() {
        run(14, 950);
        run(90, 950);
        assertEquals(100, share);
    }

    @Test
    public void oneLuckyAnswerDoesNotKeepVideoDown() {
        run(10, 190);
        run(1, 30);
        run(5, 190);
        run(4, 700);
        assertTrue(share < 100);
        run(60, 190);
        assertEquals(100, share);
    }

    @Test
    public void severalLuckyAnswersDoNotKeepVideoDownForGood() {
        run(10, 30);
        run(3, 500);
        int lowered = share;
        assertTrue(lowered > 0 && lowered < 100);
        run(25, 190);
        assertEquals(lowered, share);
        run(40, 190);
        assertEquals(100, share);
    }

    @Test
    public void aQueueOfTheVideoItselfDoesNotBecomeNormal() {
        run(10, 50);
        // Each time video goes up, the delay does too.
        for (int i = 0; i < 20; i++) run(30, share == 100 ? 600 : share >= 35 ? 250 : 60);
        run(3, 600);
        assertTrue(share < 100);
    }

    @Test
    public void staysPausedWhileCommandsHardlyGetThrough() {
        run(5, 50);
        run(60, 4_000);
        assertEquals(0, share);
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
