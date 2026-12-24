package com.github.nikipo.ussoi.control;

import static com.github.nikipo.ussoi.control.ConnectionFsm.State.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.github.nikipo.ussoi.control.ConnectionFsm.State;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ConnectionFsmTest {

    private final List<String> done = new ArrayList<>();
    private final List<Long> delays = new ArrayList<>();
    private int generation;
    private String reason;

    private final ConnectionFsm fsm = new ConnectionFsm(new ConnectionFsm.Effects() {
        @Override
        public void login(int g) {
            generation = g;
            done.add("login");
        }

        @Override
        public void openSocket(int g, String token) {
            generation = g;
            done.add("socket " + token);
        }

        @Override
        public void dropConnection() {
            done.add("drop");
        }

        @Override
        public void startRetryTimer(int g, long delayMs) {
            generation = g;
            delays.add(delayMs);
        }

        @Override
        public void cancelRetryTimer() {
        }

        @Override
        public void release() {
            done.add("release");
        }

        @Override
        public void onState(State state, String why) {
            reason = why;
        }
    }, new Backoff(1_000, 30_000, () -> 0));

    private void goOnline() {
        fsm.start();
        fsm.loginSucceeded(generation, "t1");
        fsm.socketOpened(generation);
        fsm.greeted(generation, Protocol.VERSION);
        assertEquals(ONLINE, fsm.state());
        done.clear();
    }

    @Test
    public void logsInThenConnects() {
        goOnline();
        assertEquals("t1", fsm.token());
    }

    @Test
    public void wrongPasswordIsFinal() {
        fsm.start();
        fsm.loginRefused(generation, "wrong password");
        assertEquals(REJECTED, fsm.state());
        assertEquals("wrong password", reason);
        fsm.networkChanged();
        assertEquals(REJECTED, fsm.state());
    }

    @Test
    public void failedLoginIsRetried() {
        fsm.start();
        fsm.loginFailed(generation, "no answer");
        assertEquals(BACKOFF, fsm.state());
        fsm.retryTimerFired(generation);
        assertEquals(AUTHENTICATING, fsm.state());
    }

    @Test
    public void lostSocketKeepsTheToken() {
        goOnline();
        fsm.socketEnded(generation, 0, "lost");
        assertEquals(BACKOFF, fsm.state());
        fsm.retryTimerFired(generation);
        assertEquals(Arrays.asList("drop", "drop", "socket t1"), done);
    }

    @Test
    public void invalidTokenLogsInAgainAtOnce() {
        goOnline();
        fsm.socketEnded(generation, 4401, "");
        assertEquals(AUTHENTICATING, fsm.state());
        assertNull(fsm.token());
    }

    @Test
    public void freshTokenThatIsRefusedBacksOff() {
        fsm.start();
        fsm.loginSucceeded(generation, "t1");
        fsm.socketOpened(generation);
        fsm.socketEnded(generation, 4401, "");
        assertEquals(BACKOFF, fsm.state());
        fsm.retryTimerFired(generation);
        assertEquals(AUTHENTICATING, fsm.state());
    }

    @Test
    public void replacedIsFinal() {
        goOnline();
        fsm.socketEnded(generation, 4409, "");
        assertEquals(REJECTED, fsm.state());
    }

    @Test
    public void wrongVersionWaitsForAnUpdate() {
        goOnline();
        fsm.socketEnded(generation, 4426, "Update the app.");
        assertEquals(BACKOFF, fsm.state());
        assertEquals("Update the app.", reason);
        assertEquals(Arrays.asList(ConnectionFsm.VERSION_RETRY_MS), delays);
        fsm.retryTimerFired(generation);
        fsm.socketOpened(generation);
        fsm.greeted(generation, Protocol.VERSION);
        assertEquals(ONLINE, fsm.state());
    }

    @Test
    public void wrongVersionAtLoginWaitsToo() {
        fsm.start();
        fsm.wrongVersion(generation, "Update the app.");
        assertEquals(BACKOFF, fsm.state());
        assertEquals(Arrays.asList(ConnectionFsm.VERSION_RETRY_MS), delays);
    }

    @Test
    public void takesANewerServerButNoOlderOne() {
        fsm.start();
        fsm.loginSucceeded(generation, "t1");
        fsm.socketOpened(generation);
        fsm.greeted(generation, Protocol.VERSION + 1);
        assertEquals(ONLINE, fsm.state());
        fsm.greeted(generation, Protocol.VERSION - 1);
        assertEquals(BACKOFF, fsm.state());
    }

    @Test
    public void delaysGrowUntilTheServerGreets() {
        fsm.start();
        for (int i = 0; i < 6; i++) {
            fsm.loginFailed(generation, "x");
            fsm.retryTimerFired(generation);
        }
        assertEquals(Arrays.asList(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), delays);
        delays.clear();
        fsm.loginSucceeded(generation, "t1");
        fsm.socketOpened(generation);
        fsm.greeted(generation, Protocol.VERSION);
        fsm.socketEnded(generation, 0, "lost");
        assertEquals(Arrays.asList(1_000L), delays);
    }

    @Test
    public void newNetworkRetriesAtOnceFromEveryLiveState() {
        fsm.start();
        fsm.loginFailed(generation, "x");
        fsm.networkChanged();
        assertEquals(AUTHENTICATING, fsm.state());
        fsm.loginSucceeded(generation, "t1");
        fsm.socketOpened(generation);
        fsm.networkChanged();
        assertEquals(CONNECTING, fsm.state());
    }

    @Test
    public void answersOfAnOlderAttemptAreIgnored() {
        goOnline();
        int old = generation;
        fsm.networkChanged();
        fsm.socketEnded(old, 4409, "replaced");
        assertEquals(CONNECTING, fsm.state());
        fsm.socketOpened(old);
        assertEquals(CONNECTING, fsm.state());
    }

    @Test
    public void stopWorksFromEveryState() {
        for (int steps = 1; steps <= 5; steps++) {
            ConnectionFsmTest fresh = new ConnectionFsmTest();
            fresh.runSteps(steps);
            fresh.done.clear();
            int old = fresh.generation;
            fresh.fsm.stop();
            assertEquals(STOPPING, fresh.fsm.state());
            assertEquals(Arrays.asList("drop", "release"), fresh.done);
            fresh.fsm.loginSucceeded(old, "late");
            fresh.fsm.socketOpened(old);
            fresh.fsm.retryTimerFired(old);
            fresh.fsm.networkChanged();
            assertEquals(STOPPING, fresh.fsm.state());
            fresh.fsm.released();
            fresh.fsm.start();
            assertEquals(STOPPED, fresh.fsm.state());
        }
    }

    private void runSteps(int count) {
        if (count > 1) fsm.start();
        if (count > 2) fsm.loginSucceeded(generation, "t");
        if (count > 3) fsm.socketOpened(generation);
        if (count > 4) fsm.socketEnded(generation, 0, "lost");
    }
}
