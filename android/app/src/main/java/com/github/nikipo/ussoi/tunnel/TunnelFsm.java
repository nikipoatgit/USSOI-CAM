package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.control.Backoff;
import com.github.nikipo.ussoi.logging.AppLog;

import java.util.Arrays;

import ussoi.v1.Error;

/**
 * Decides what one tunnel does next. Pure logic; answers from older attempts are ignored by generation.
 * {@link Tunnel} owns it, does the work through {@link Effects} and calls it on the control thread only.
 *
 * <p>The generation is a number that grows with every new attempt and every end. An event carries the generation it
 * belongs to, so a late one from an earlier attempt changes nothing.
 */
final class TunnelFsm {

    /**
     * CLOSED: not wanted. OPENING: an attempt runs. OPEN: bytes flow. RETRYING: waits for the next attempt.
     * FAILED: trying again cannot help, so it waits for a new start.
     */
    enum State {CLOSED, OPENING, OPEN, RETRYING, FAILED}

    /** The work that the state machine asks for. */
    interface Effects {
        /** Starts a new attempt. Its result comes back with this generation. */
        void open(int generation);

        /** Ends the current attempt, if any. */
        void close();

        /** Calls {@link #retryTimerFired} with this generation after the delay. */
        void startRetryTimer(int generation, long delayMs);

        /** Stops the timer. Also called when none runs. */
        void cancelRetryTimer();

        /** @param error why, in RETRYING and FAILED; otherwise null */
        void onState(State state, Error error);
    }

    private final String name;
    private final Effects effects;
    private final Backoff backoff;
    private State state = State.CLOSED;
    private String requestId = "";
    private int generation;

    /**
     * @param name    the id of the tunnel, for the log
     * @param backoff the delays between attempts
     */
    TunnelFsm(String name, Effects effects, Backoff backoff) {
        this.name = name;
        this.effects = effects;
        this.backoff = backoff;
    }

    State state() {
        return state;
    }

    /** Whether this is the generation of the newest attempt, and that one has not ended. */
    boolean isCurrent(int from) {
        return from == generation;
    }

    /** The request that last started or stopped the tunnel. */
    String requestId() {
        return requestId;
    }

    /**
     * Opens the tunnel, also at once from RETRYING or FAILED. Ignored while it is opening or open.
     *
     * @param rid the id of the request, or empty if the app starts it by itself
     */
    void start(String rid) {
        if (state == State.OPENING || state == State.OPEN) {
            ignored("start");
            return;
        }
        requestId = rid;
        backoff.reset();
        attempt("start requested");
    }

    /** Opens the tunnel in another way: ends a running attempt and starts a new one at once, from any state. */
    void restart(String rid) {
        requestId = rid;
        backoff.reset();
        attempt("another path chosen");
    }

    /**
     * The attempt has reached the device and the server.
     *
     * @param from the generation of the attempt
     */
    void opened(int from) {
        if (isStale(from, "opened", State.OPENING)) return;
        backoff.reset();
        enter(State.OPEN, null, "device and server connected");
    }

    /**
     * Ends a running attempt and tries again soon. The attempt runs over a network that is gone, which it would notice
     * only much later.
     */
    void networkChanged(Error error) {
        if (state == State.OPENING || state == State.OPEN) lost(generation, error);
    }

    /**
     * The device or the server connection could not be opened or was lost. Another attempt follows after a delay.
     *
     * @param from the generation of the attempt
     */
    void lost(int from, Error error) {
        if (isStale(from, "loss", State.OPENING, State.OPEN)) return;
        end();
        enter(State.RETRYING, error, error.getMessage());
        effects.startRetryTimer(generation, backoff.next());
    }

    /**
     * The attempt ended for a reason that another try cannot fix.
     *
     * @param from the generation of the attempt
     */
    void failed(int from, Error error) {
        if (isStale(from, "failure", State.OPENING, State.OPEN)) return;
        end();
        enter(State.FAILED, error, error.getMessage());
    }

    /**
     * The delay is over, so the next attempt starts.
     *
     * @param from the generation the timer was started with
     */
    void retryTimerFired(int from) {
        if (isStale(from, "retry timer", State.RETRYING)) return;
        attempt("retry");
    }

    /** The control connection is back, so there is no reason to wait. */
    void retryNow() {
        if (state == State.RETRYING) attempt("server reachable");
    }

    /**
     * Ends the tunnel from any state. Ignored if it is closed already.
     *
     * @param rid the id of the request, or empty if the app stops it by itself
     */
    void stop(String rid) {
        if (state == State.CLOSED) {
            ignored("stop");
            return;
        }
        requestId = rid;
        end();
        enter(State.CLOSED, null, "stop requested");
    }

    /** Ends what is left of the last attempt and starts a new one. */
    private void attempt(String reason) {
        end();
        enter(State.OPENING, null, reason);
        effects.open(generation);
    }

    /** Ends the attempt and the timer, and makes everything they still report stale. */
    private void end() {
        generation++;
        effects.cancelRetryTimer();
        effects.close();
    }

    private void enter(State next, Error error, String reason) {
        AppLog.i("tunnel." + name, requestId, state + " -> " + next + " (" + reason + ")");
        state = next;
        effects.onState(next, error);
    }

    /** Whether an event comes from an older attempt or does not fit the state. Such an event is logged and ignored. */
    private boolean isStale(int from, String event, State... expected) {
        if (from == generation && Arrays.asList(expected).contains(state)) return false;
        ignored(event);
        return true;
    }

    private void ignored(String event) {
        AppLog.i("tunnel." + name, requestId, "ignored " + event + " in " + state);
    }
}
