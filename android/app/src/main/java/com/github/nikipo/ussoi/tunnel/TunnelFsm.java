package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.control.Backoff;
import com.github.nikipo.ussoi.logging.AppLog;

import ussoi.v1.Error;

/** Decides what one tunnel does next. Pure logic; answers from older attempts are ignored by generation. */
final class TunnelFsm {

    enum State {CLOSED, OPENING, OPEN, RETRYING, FAILED}

    interface Effects {
        void open(int generation);

        /** Ends the current attempt, if any. */
        void close();

        void startRetryTimer(int generation, long delayMs);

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

    TunnelFsm(String name, Effects effects, Backoff backoff) {
        this.name = name;
        this.effects = effects;
        this.backoff = backoff;
    }

    State state() {
        return state;
    }

    /** The request that last started or stopped the tunnel. */
    String requestId() {
        return requestId;
    }

    void start(String rid) {
        if (state == State.OPENING || state == State.OPEN) {
            ignored("start");
            return;
        }
        requestId = rid;
        backoff.reset();
        attempt("start requested");
    }

    void opened(int from) {
        if (isStale(from, "opened")) return;
        backoff.reset();
        enter(State.OPEN, null, "device and server connected");
    }

    /** The attempt runs over a network that is gone, which it would notice only much later. */
    void networkChanged(Error error) {
        if (state == State.OPENING || state == State.OPEN) lost(generation, error);
    }

    /** The device or the server connection could not be opened or was lost. */
    void lost(int from, Error error) {
        if (state != State.OPENING && state != State.OPEN || from != generation) {
            ignored("loss");
            return;
        }
        end();
        enter(State.RETRYING, error, error.getMessage());
        effects.startRetryTimer(generation, backoff.next());
    }

    /** Trying again cannot help. */
    void failed(int from, Error error) {
        if (state != State.OPENING && state != State.OPEN || from != generation) {
            ignored("failure");
            return;
        }
        end();
        enter(State.FAILED, error, error.getMessage());
    }

    void retryTimerFired(int from) {
        if (state != State.RETRYING || from != generation) {
            ignored("retry timer");
            return;
        }
        attempt("retry");
    }

    /** The control connection is back, so there is no reason to wait. */
    void retryNow() {
        if (state == State.RETRYING) attempt("server reachable");
    }

    void stop(String rid) {
        if (state == State.CLOSED) {
            ignored("stop");
            return;
        }
        requestId = rid;
        end();
        enter(State.CLOSED, null, "stop requested");
    }

    private void attempt(String reason) {
        end();
        enter(State.OPENING, null, reason);
        effects.open(generation);
    }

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

    private boolean isStale(int from, String event) {
        if (from == generation && state == State.OPENING) return false;
        ignored(event);
        return true;
    }

    private void ignored(String event) {
        AppLog.i("tunnel." + name, requestId, "ignored " + event + " in " + state);
    }
}
