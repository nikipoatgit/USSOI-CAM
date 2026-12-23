package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.CloseCodes;

/**
 * Decides what the connection to the server does next. Pure logic: the work is done by {@link Effects}.
 * Each attempt has a generation number, and answers that belong to an older one are ignored.
 */
public final class ConnectionFsm {

    public enum State {IDLE, AUTHENTICATING, CONNECTING, ONLINE, BACKOFF, STOPPING, STOPPED, REJECTED}

    public interface Effects {
        void login(int generation);

        void openSocket(int generation, String token);

        /** Ends the login call or socket of the current attempt, if any. */
        void dropConnection();

        void startRetryTimer(int generation, long delayMs);

        void cancelRetryTimer();

        /** Release everything, then call {@link #released()}. */
        void release();

        void onState(State state, String reason);
    }

    private final Effects effects;
    private final Backoff backoff;
    private State state = State.IDLE;
    private int generation;
    // Read by tunnel threads.
    private volatile String token;
    private boolean greeted;

    public ConnectionFsm(Effects effects, Backoff backoff) {
        this.effects = effects;
        this.backoff = backoff;
    }

    public State state() {
        return state;
    }

    public boolean isCurrent(int attempt) {
        return attempt == generation;
    }

    /** The device token, or null while there is none. */
    public String token() {
        return token;
    }

    public void start() {
        if (state != State.IDLE) {
            ignored("start");
            return;
        }
        attempt("started");
    }

    public void loginSucceeded(int from, String newToken) {
        if (isStale(from, State.AUTHENTICATING, "login success")) return;
        token = newToken;
        attempt("logged in");
    }

    public void loginRefused(int from, String reason) {
        if (isStale(from, State.AUTHENTICATING, "login refusal")) return;
        reject(reason);
    }

    public void loginFailed(int from, String reason) {
        if (isStale(from, State.AUTHENTICATING, "login failure")) return;
        backOff(reason);
    }

    public void socketOpened(int from) {
        if (isStale(from, State.CONNECTING, "socket open")) return;
        greeted = false;
        enter(State.ONLINE, "socket open");
    }

    /** The server's greeting proves the token and the connection, so failures count from zero again. */
    public void greeted(int from, int protocolVersion) {
        if (isStale(from, State.ONLINE, "greeting")) return;
        if (protocolVersion != Protocol.VERSION) {
            reject(versionMessage());
            return;
        }
        greeted = true;
        backoff.reset();
    }

    public void socketEnded(int from, int code, String reason) {
        if (from != generation || (state != State.CONNECTING && state != State.ONLINE)) {
            ignored("socket end " + code);
            return;
        }
        boolean wasGreeted = state == State.ONLINE && greeted;
        switch (code) {
            case CloseCodes.REPLACED:
                reject("Another connection with this phone's identity replaced this one.");
                break;
            case CloseCodes.WRONG_VERSION:
                reject(versionMessage());
                break;
            case CloseCodes.TOKEN_INVALID:
            case CloseCodes.UNKNOWN:
                token = null;
                // A server that refuses fresh tokens must not be asked in a tight loop.
                if (wasGreeted) attempt("the server asked for a new login");
                else backOff("The server did not accept this phone's login.");
                break;
            default:
                backOff(reason == null || reason.isEmpty() ? "The connection to the server was lost." : reason);
        }
    }

    public void retryTimerFired(int from) {
        if (isStale(from, State.BACKOFF, "retry timer")) return;
        attempt("retry");
    }

    /** Whatever ran over the old network is lost, so start again at once. */
    public void networkChanged() {
        switch (state) {
            case BACKOFF:
            case AUTHENTICATING:
            case CONNECTING:
            case ONLINE:
                attempt("the phone changed network");
                break;
            default:
                ignored("network change");
        }
    }

    public void stop() {
        if (state == State.STOPPING || state == State.STOPPED) {
            ignored("stop");
            return;
        }
        endAttempt();
        enter(State.STOPPING, "stop requested");
        effects.release();
    }

    public void released() {
        if (state != State.STOPPING) {
            ignored("released");
            return;
        }
        token = null;
        enter(State.STOPPED, "everything released");
    }

    private void attempt(String reason) {
        endAttempt();
        if (token == null) {
            enter(State.AUTHENTICATING, reason);
            effects.login(generation);
        } else {
            enter(State.CONNECTING, reason);
            effects.openSocket(generation, token);
        }
    }

    private void backOff(String reason) {
        endAttempt();
        enter(State.BACKOFF, reason);
        effects.startRetryTimer(generation, backoff.next());
    }

    private void reject(String reason) {
        endAttempt();
        token = null;
        enter(State.REJECTED, reason);
    }

    private void endAttempt() {
        generation++;
        effects.cancelRetryTimer();
        effects.dropConnection();
    }

    private void enter(State next, String reason) {
        AppLog.i("connection", state + " -> " + next + " (" + reason + ")");
        state = next;
        effects.onState(next, reason);
    }

    private boolean isStale(int from, State expected, String event) {
        if (from == generation && state == expected) return false;
        ignored(event);
        return true;
    }

    private void ignored(String event) {
        AppLog.i("connection", "ignored " + event + " in " + state);
    }

    private static String versionMessage() {
        return "The app and the server have different versions. Update the older one.";
    }
}
