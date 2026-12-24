package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.CloseCodes;

/**
 * Decides what the connection to the server does next. Pure logic: the work is done by {@link Effects}.
 * Each attempt has a generation number, and answers that belong to an older one are ignored.
 * {@link Session} owns it and calls it on the control thread only, except for {@link #token()}.
 * It runs once: after {@link State#STOPPED} it cannot start again.
 */
public final class ConnectionFsm {

    /**
     * The states of the connection.
     * <ul>
     * <li>{@code IDLE}: not started yet.
     * <li>{@code AUTHENTICATING}: the HTTP login runs.
     * <li>{@code CONNECTING}: there is a token, and the control socket is being opened.
     * <li>{@code ONLINE}: the control socket is open. The server's greeting may still be on its way.
     * <li>{@code BACKOFF}: the last attempt failed. A timer starts the next one.
     * <li>{@code STOPPING}: a stop was requested, and everything is being released.
     * <li>{@code STOPPED}: everything is released. This is the end.
     * <li>{@code REJECTED}: the server refused this phone. It does not retry by itself, only {@link #stop()} leads on.
     * </ul>
     */
    public enum State {IDLE, AUTHENTICATING, CONNECTING, ONLINE, BACKOFF, STOPPING, STOPPED, REJECTED}

    /** The work behind the decisions. All methods are called on the thread that calls the state machine. */
    public interface Effects {
        /**
         * Starts a login. Its result goes to {@link #loginSucceeded}, {@link #loginRefused}, {@link #wrongVersion} or
         * {@link #loginFailed}.
         *
         * @param generation the attempt, to be passed back with the result
         */
        void login(int generation);

        /**
         * Opens the control socket. Its events go to {@link #socketOpened} and {@link #socketEnded}.
         *
         * @param generation the attempt, to be passed back with each event
         */
        void openSocket(int generation, String token);

        /** Ends the login call or socket of the current attempt, if any. */
        void dropConnection();

        /** Calls {@link #retryTimerFired} with this generation after the delay. */
        void startRetryTimer(int generation, long delayMs);

        /** Stops the retry timer. Does nothing if none runs. */
        void cancelRetryTimer();

        /** Release everything, then call {@link #released()}. */
        void release();

        /**
         * The state has changed.
         *
         * @param reason why, in words that the user may see
         */
        void onState(State state, String reason);
    }

    /** A version mismatch lasts until somebody updates one side, so asking often is of no use. */
    static final long VERSION_RETRY_MS = 60_000;

    private final Effects effects;
    private final Backoff backoff;
    private State state = State.IDLE;
    /** Number of the current attempt. It grows whenever an attempt ends. */
    private int generation;
    // Read by tunnel threads.
    private volatile String token;
    /** Whether the server has greeted on the current socket. */
    private boolean greeted;

    /** @param backoff gives the delays between failed attempts; only this object may use it */
    public ConnectionFsm(Effects effects, Backoff backoff) {
        this.effects = effects;
        this.backoff = backoff;
    }

    public State state() {
        return state;
    }

    /** Whether an event with this generation still belongs to the current attempt. */
    public boolean isCurrent(int attempt) {
        return attempt == generation;
    }

    /** The device token, or {@code null} while there is none. May be called from any thread. */
    public String token() {
        return token;
    }

    /** Begins the first attempt. Works only once, in {@link State#IDLE}. */
    public void start() {
        if (state != State.IDLE) {
            ignored("start");
            return;
        }
        attempt("started");
    }

    /**
     * The login gave a token, so the control socket is opened next.
     *
     * @param from generation of the attempt that this answer belongs to
     */
    public void loginSucceeded(int from, String newToken) {
        if (isStale(from, State.AUTHENTICATING, "login success")) return;
        token = newToken;
        attempt("logged in");
    }

    /**
     * The server refused the login, and trying again cannot help. Ends in {@link State#REJECTED}.
     *
     * @param from generation of the attempt that this answer belongs to
     */
    public void loginRefused(int from, String reason) {
        if (isStale(from, State.AUTHENTICATING, "login refusal")) return;
        reject(reason);
    }

    /**
     * App and server have versions that do not work together. A phone may run unattended, so this does not end the
     * connection: it is tried again now and then, and works as soon as the older side is updated.
     *
     * @param from generation of the attempt that this answer belongs to
     */
    public void wrongVersion(int from, String reason) {
        if (isStale(from, State.AUTHENTICATING, "version mismatch")) return;
        waitForUpdate(reason);
    }

    /**
     * The login did not work this time. It is tried again after a delay.
     *
     * @param from generation of the attempt that this answer belongs to
     */
    public void loginFailed(int from, String reason) {
        if (isStale(from, State.AUTHENTICATING, "login failure")) return;
        backOff(reason);
    }

    /**
     * The control socket is open.
     *
     * @param from generation of the attempt that the socket belongs to
     */
    public void socketOpened(int from) {
        if (isStale(from, State.CONNECTING, "socket open")) return;
        greeted = false;
        enter(State.ONLINE, "socket open");
    }

    /**
     * The server's greeting proves the token and the connection, so failures count from zero again.
     * The server has accepted this app's version before. A server that is older than the app is not used.
     */
    public void greeted(int from, int protocolVersion) {
        if (isStale(from, State.ONLINE, "greeting")) return;
        if (protocolVersion < Protocol.VERSION) {
            waitForUpdate("This app is newer than the server. Update the server.");
            return;
        }
        greeted = true;
        backoff.reset();
    }

    /**
     * The control socket could not be opened or has ended. The close code decides whether to reject, log in again or
     * retry.
     *
     * @param from   generation of the attempt that the socket belongs to
     * @param code   a close code, see {@link CloseCodes}
     * @param reason what happened, in words for the user; may be {@code null} or empty
     */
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
                waitForUpdate(reason == null || reason.isEmpty()
                        ? "The app and the server have different versions. Update the older one." : reason);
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

    /**
     * The retry delay is over.
     *
     * @param from generation that was given to {@link Effects#startRetryTimer}
     */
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

    /** Ends the connection for good and releases everything. Works in every state, and a second call does nothing. */
    public void stop() {
        if (state == State.STOPPING || state == State.STOPPED) {
            ignored("stop");
            return;
        }
        endAttempt();
        enter(State.STOPPING, "stop requested");
        effects.release();
    }

    /** Everything is released, as asked for with {@link Effects#release()}. Ends in {@link State#STOPPED}. */
    public void released() {
        if (state != State.STOPPING) {
            ignored("released");
            return;
        }
        token = null;
        enter(State.STOPPED, "everything released");
    }

    /** Ends the current attempt and starts a new one: with the token if there is one, otherwise with a login. */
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

    /** Ends the current attempt and waits before the next one. */
    private void backOff(String reason) {
        endAttempt();
        enter(State.BACKOFF, reason);
        effects.startRetryTimer(generation, backoff.next());
    }

    /** Like {@link #backOff}, but with a long delay. */
    private void waitForUpdate(String reason) {
        endAttempt();
        enter(State.BACKOFF, reason);
        effects.startRetryTimer(generation, VERSION_RETRY_MS);
    }

    /** Ends the current attempt for good and forgets the token. */
    private void reject(String reason) {
        endAttempt();
        token = null;
        enter(State.REJECTED, reason);
    }

    /** Drops timer, login and socket. The new generation makes their late events stale. */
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

    /** Whether an event is too late or does not fit the state. If so, it is logged and must be ignored. */
    private boolean isStale(int from, State expected, String event) {
        if (from == generation && state == expected) return false;
        ignored(event);
        return true;
    }

    private void ignored(String event) {
        AppLog.i("connection", "ignored " + event + " in " + state);
    }
}
