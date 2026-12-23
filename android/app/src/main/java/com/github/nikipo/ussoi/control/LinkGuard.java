package com.github.nikipo.ussoi.control;

import java.util.Arrays;

/**
 * Makes video give way to commands, telemetry and tunnels. It measures how long a small message takes to the server
 * and back, because data also waits in Android's buffers and in the radio, where the app cannot see it. When that
 * time grows, video gets a smaller share of its bitrate, and none in the end. Pure logic for one thread.
 */
final class LinkGuard {

    static final long TICK_MS = 500;
    /** Percent of the wanted video bitrate. */
    private static final int[] SHARES = {100, 60, 35, 20, 10, 0};
    private static final int LOWEST_WITH_VIDEO = SHARES.length - 2;

    /** Delay above the normal one. */
    private static final long GOOD_MS = 150;
    private static final long WEAK_MS = 300;
    private static final long VERY_WEAK_MS = 1_500;
    /** A connection that begins on a crowded link must not take that for normal. */
    private static final long MAX_NORMAL_MS = 600;
    /** With a delay above this, commands hardly work, so video stays paused. */
    private static final long MAX_NORMAL_WITHOUT_VIDEO_MS = 2_000;
    /** Answers without video from which the normal delay is learned again. */
    private static final int LEARN_FROM = 8;

    /** One late answer is common on mobile networks, a second of them is not. */
    private static final long WEAK_FOR_MS = 1_000;
    /** Time for the queues to drain before the effect of a step is judged. */
    private static final long LOWER_WAIT_MS = 2_000;
    /** Pausing is the last resort: the lowest video gets longer to prove that it is still too much. */
    private static final long PAUSE_WAIT_MS = 4_000;
    private static final long RAISE_WAIT_MS = 5_000;
    private static final long MAX_RAISE_WAIT_MS = 60_000;
    /** A step up that has to be taken back this soon was too early, so the next one waits longer. */
    private static final long RAISE_TRIAL_MS = 10_000;
    /** After this long at a lowered share with a delay that is neither good nor weak, the normal one may be too low. */
    private static final long STUCK_MS = 30_000;

    private int probeId;
    private boolean waiting;
    private long sentAtMs;
    private long lastDelayMs;
    private long previousDelayMs;
    private long normalMs;
    /** The normal delay as far as it is certain that video did not cause it. */
    private long provenMs;
    private boolean measured;
    /** Whether no video is on its way, so that a delay belongs to the link itself. */
    private boolean withoutVideo;
    private final long[] delaysWithoutVideo = new long[LEARN_FROM];
    private int learned;

    private int step;
    private boolean weak;
    private long weakSinceMs;
    private long lastWeakMs;
    private boolean good;
    private long goodSinceMs;
    private long changedAtMs;
    private boolean raisedLast;
    private long raiseWaitMs = RAISE_WAIT_MS;

    /** A new connection may take another path, so the normal delay is learned again. The video share stays. */
    void connected() {
        waiting = false;
        measured = false;
        learned = 0;
        weak = false;
        good = false;
    }

    /** One probe at a time, so that they cannot pile up on a slow link. */
    boolean wantsProbe() {
        return !waiting;
    }

    int nextProbe(long nowMs) {
        waiting = true;
        sentAtMs = nowMs;
        return ++probeId;
    }

    void answered(int id, long nowMs) {
        if (!waiting || id != probeId) return;
        waiting = false;
        lastDelayMs = nowMs - sentAtMs;
        if (measured) {
            // Two in a row, because one lucky answer in hours says nothing about the link.
            normalMs = Math.min(normalMs, Math.max(lastDelayMs, previousDelayMs));
            provenMs = Math.min(provenMs, normalMs);
        } else {
            normalMs = provenMs = Math.min(MAX_NORMAL_MS, lastDelayMs);
        }
        previousDelayMs = lastDelayMs;
        measured = true;
        if (withoutVideo) learnFrom(lastDelayMs);
    }

    /** The link itself can become slower for good, for example from LTE to 3G. Then a pause does not help. */
    private void learnFrom(long delayMs) {
        delaysWithoutVideo[learned++] = delayMs;
        if (learned < LEARN_FROM) return;
        learned = 0;
        Arrays.sort(delaysWithoutVideo);
        normalMs = provenMs = Math.min(MAX_NORMAL_WITHOUT_VIDEO_MS, delaysWithoutVideo[1]);
    }

    private void setWithoutVideo(boolean now) {
        if (!now) learned = 0;
        withoutVideo = now;
    }

    /** Called every {@link #TICK_MS} while connected. Returns the percentage of its bitrate that video may use. */
    int update(long nowMs, boolean streaming) {
        setWithoutVideo(!streaming || step == SHARES.length - 1 && nowMs - changedAtMs >= LOWER_WAIT_MS);
        if (!streaming) {
            step = 0;
            raiseWaitMs = RAISE_WAIT_MS;
            weak = false;
            good = false;
            raisedLast = false;
            return SHARES[step];
        }
        if (!measured) return SHARES[step];
        long extraMs = delayMs(nowMs) - normalMs;
        if (extraMs < WEAK_MS) {
            weak = false;
        } else if (!weak) {
            weak = true;
            weakSinceMs = nowMs;
        } else if (nowMs - weakSinceMs >= WEAK_FOR_MS) {
            lower(nowMs, extraMs >= VERY_WEAK_MS);
        }
        if (weak) lastWeakMs = nowMs;
        if (step > 0 && step < SHARES.length - 1 && nowMs - Math.max(changedAtMs, lastWeakMs) >= STUCK_MS) {
            // Only this far: a queue that video itself keeps up must not become normal little by little.
            normalMs = Math.max(normalMs, Math.min(provenMs + GOOD_MS, delayMs(nowMs)));
            extraMs = delayMs(nowMs) - normalMs;
        }
        if (extraMs >= GOOD_MS) {
            good = false;
        } else if (!good) {
            good = true;
            goodSinceMs = nowMs;
        } else {
            raise(nowMs);
        }
        return SHARES[step];
    }

    long delayMs(long nowMs) {
        return waiting ? Math.max(lastDelayMs, nowMs - sentAtMs) : lastDelayMs;
    }

    /** Whether something is queued on the way to the server, so that what is not urgent should wait. */
    boolean isSlow(long nowMs) {
        return measured && delayMs(nowMs) - normalMs >= GOOD_MS;
    }

    private void lower(long nowMs, boolean veryWeak) {
        if (step == SHARES.length - 1) return;
        long waitMs = step == LOWEST_WITH_VIDEO ? PAUSE_WAIT_MS : veryWeak ? 0 : LOWER_WAIT_MS;
        if (step > 0 && nowMs - changedAtMs < waitMs) return;
        if (raisedLast && nowMs - changedAtMs < RAISE_TRIAL_MS) {
            raiseWaitMs = Math.min(MAX_RAISE_WAIT_MS, raiseWaitMs * 2);
        }
        step = veryWeak && step < LOWEST_WITH_VIDEO ? LOWEST_WITH_VIDEO : step + 1;
        changedAtMs = nowMs;
        raisedLast = false;
    }

    private void raise(long nowMs) {
        if (step == 0) {
            if (nowMs - changedAtMs >= MAX_RAISE_WAIT_MS) raiseWaitMs = RAISE_WAIT_MS;
            return;
        }
        if (nowMs - Math.max(goodSinceMs, changedAtMs) < raiseWaitMs) return;
        step--;
        changedAtMs = nowMs;
        raisedLast = true;
    }
}
