package com.github.nikipo.ussoi.media.stream;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.StartStream;

/**
 * Who owns the stream and what it is doing. Every end, wanted or not, passes through STOPPING, so OFF and FAILED
 * always mean that nothing is left open. Not thread-safe: one thread calls it.
 * It only decides. {@link StreamService} does the work through {@link Actions} and reports back with {@link #opened},
 * {@link #connected}, {@link #fail} and {@link #closed}. A call that does not fit the state is ignored or refused.
 */
final class StreamFsm {
    /**
     * OFF: nothing is open. STARTING: camera and encoder are opening. WAITING_FOR_PEER: they are ready, and the browser
     * is not connected yet. LIVE: the browser is connected, or has a short interruption. STOPPING: everything is being
     * released. FAILED: like OFF, after an error.
     */
    public enum State {OFF, STARTING, WAITING_FOR_PEER, LIVE, STOPPING, FAILED}

    private static final String COMPONENT = "stream";
    /** How long WAITING_FOR_PEER may last before the stream fails. */
    static final long CONNECT_TIMEOUT_MS = 15_000;
    /** How long an interruption in LIVE may last before the stream fails. */
    static final long RECOVER_TIMEOUT_MS = 10_000;

    /** The work the state machine orders. */
    public interface Actions {
        /** Open camera and encoder, then call {@link #opened} or {@link #fail}. */
        void open(Start start);

        /** Release everything, also a half-finished open, then call {@link #closed}. */
        void close();

        /** The state is new. Called before the action that belongs to it, and before replies are sent. */
        void onStateChanged();
    }

    /** One timer that runs its task on the thread of the state machine. */
    public interface Timer {
        /** Replaces a timer that is already running. */
        void start(long delayMs, Runnable task);

        void cancel();
    }

    /** One request to start a stream, with all that is needed to open it. It is answered once. */
    public static final class Start {
        public final String peerId;
        public final String requestId;
        /** The checked command, with the bitrate filled in. */
        public final StartStream command;
        /** Holds credentials: never log it. */
        public final List<IceServer> iceServers;
        private final Completion reply;
        private boolean answered;

        public Start(String peerId, String requestId, StartStream command, List<IceServer> iceServers,
                     Completion reply) {
            this.peerId = peerId;
            this.requestId = requestId;
            this.command = command;
            this.iceServers = iceServers;
            this.reply = reply;
        }

        /**
         * Answers the request. Only the first call counts.
         * @param error {@code null} on success
         */
        private void answer(Error error) {
            if (answered) return;
            answered = true;
            reply.done(error);
        }
    }

    private final Actions actions;
    private final Timer timer;
    /** Stop requests that wait until everything is released. */
    private final List<Completion> stopReplies = new ArrayList<>();
    private State state = State.OFF;
    private Start current;
    /** The start that took over. It begins when the old stream is released, otherwise {@code null}. */
    private Start next;
    /** Why the stream is ending or has failed, or {@code null} for a wanted end. */
    private Error error;
    /** The connection is interrupted, and the recover timer runs. Only in LIVE. */
    private boolean recovering;

    public StreamFsm(Actions actions, Timer timer) {
        this.actions = actions;
        this.timer = timer;
    }

    public State state() {
        return state;
    }

    /** Returns the start of the stream that is open, opening or closing. {@code null} in OFF and FAILED. */
    public Start current() {
        return current;
    }

    /** Returns why the stream failed. Set only in FAILED, otherwise {@code null}. */
    public Error error() {
        return state == State.FAILED ? error : null;
    }

    /** Returns true in WAITING_FOR_PEER and LIVE, when camera, encoder and peer connection exist. */
    public boolean isRunning() {
        return state == State.WAITING_FOR_PEER || state == State.LIVE;
    }

    /**
     * Checks whether a browser may change the stream.
     * @return {@code null} when this browser may change the stream now, otherwise why not
     */
    public Error refusal(String peerId) {
        if (state == State.OFF || state == State.FAILED) {
            return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream is not running.");
        }
        if (!current.peerId.equals(peerId)) return notOwner();
        if (!isRunning()) return inTransition();
        return null;
    }

    /**
     * Starts a stream if none is open. With {@code take_over} it first stops the open one, whoever owns it.
     * The request is answered when WAITING_FOR_PEER is reached, or with an error.
     */
    public void start(Start start) {
        switch (state) {
            case OFF:
            case FAILED:
                begin(start);
                break;
            case STOPPING:
                start.answer(inTransition());
                break;
            default:
                if (start.command.getTakeOver()) {
                    next = start;
                    tearDown(null, "taken over", start.requestId,
                            MediaException.error(ErrorCode.ERROR_CODE_BUSY, "An admin took over the stream."));
                } else if (!current.peerId.equals(start.peerId)) {
                    start.answer(notOwner());
                } else if (state == State.STARTING) {
                    start.answer(inTransition());
                } else {
                    start.answer(MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE,
                            "The stream is already running. Stop it before starting it again."));
                }
        }
    }

    /**
     * Stops the stream of this owner. It is answered when everything is released.
     * In OFF and FAILED there is nothing to release, so it succeeds at once. During STOPPING anybody may ask, and a
     * waiting take-over of the same browser is cancelled.
     */
    public void stop(String peerId, String requestId, Completion reply) {
        switch (state) {
            case OFF:
                reply.done(null);
                break;
            case FAILED:
                moveTo(State.OFF, "stop requested", requestId);
                reply.done(null);
                break;
            case STOPPING:
                if (next != null && next.peerId.equals(peerId)) cancelNext();
                stopReplies.add(reply);
                break;
            default:
                if (!current.peerId.equals(peerId)) {
                    reply.done(notOwner());
                    return;
                }
                stopReplies.add(reply);
                tearDown(null, "stop requested", requestId, stoppedEarly());
        }
    }

    /** Stops the stream of a browser that has left, and cancels its waiting take-over. */
    public void peerDisconnected(String peerId) {
        if (next != null && next.peerId.equals(peerId)) cancelNext();
        if (isActive() && current.peerId.equals(peerId)) {
            tearDown(null, "owner disconnected", current.requestId, stoppedEarly());
        }
    }

    /** Stops whoever owns the stream, and cancels a waiting take-over. */
    public void shutdown() {
        cancelNext();
        if (isActive()) tearDown(null, "shutdown", current.requestId, stoppedEarly());
    }

    /** Camera and encoder are ready. Answers the start and begins to wait for the browser. */
    public void opened() {
        if (state != State.STARTING) return;
        timer.start(CONNECT_TIMEOUT_MS, () -> failNoPath("no connection within 15 s"));
        moveTo(State.WAITING_FOR_PEER, "camera and encoder ready", current.requestId);
        current.answer(null);
    }

    /** The peer connection is up, for the first time or again after an interruption. */
    public void connected() {
        if (state == State.WAITING_FOR_PEER) {
            timer.cancel();
            moveTo(State.LIVE, "peer connected", current.requestId);
        } else if (state == State.LIVE && recovering) {
            recovering = false;
            timer.cancel();
            MediaLog.i(COMPONENT, current.requestId, "connection recovered");
        }
    }

    /** The peer connection is interrupted. The state stays LIVE while it may still recover. */
    public void disconnected() {
        if (state != State.LIVE || recovering) return;
        recovering = true;
        timer.start(RECOVER_TIMEOUT_MS, () -> failNoPath("disconnected for 10 s"));
        MediaLog.w(COMPONENT, current.requestId, "connection interrupted, waiting for it to recover", null);
    }

    /** ICE has failed. The stream ends with {@code NO_UDP_PATH}: there is no fallback through the server. */
    public void connectionFailed() {
        failNoPath("ICE failed");
    }

    /**
     * Ends an open or opening stream because of an error.
     * @param cause becomes the error of FAILED, and the answer to a start that still waits
     */
    public void fail(Error cause) {
        if (isActive()) {
            tearDown(cause, cause.getCode() + ": " + cause.getMessage(), current.requestId, cause);
        }
    }

    /** Everything is released. Moves to OFF or FAILED, answers the stops, and begins a waiting take-over. */
    public void closed() {
        if (state != State.STOPPING) return;
        String requestId = current.requestId;
        current = null;
        // Somebody who asked for a stop wants OFF, even if the stream also broke on the way.
        if (error != null && stopReplies.isEmpty() && next == null) {
            moveTo(State.FAILED, "released", requestId);
        } else {
            moveTo(State.OFF, "released", requestId);
        }
        List<Completion> replies = new ArrayList<>(stopReplies);
        stopReplies.clear();
        for (Completion reply : replies) reply.done(null);
        if (next != null) {
            Start start = next;
            next = null;
            begin(start);
        }
    }

    private void begin(Start start) {
        current = start;
        error = null;
        recovering = false;
        moveTo(State.STARTING, "start requested", start.requestId);
        actions.open(start);
    }

    /**
     * Ends the stream because the browser cannot be reached.
     * @param reason for the log
     */
    private void failNoPath(String reason) {
        if (!isRunning()) return;
        Error cause = MediaException.error(ErrorCode.ERROR_CODE_NO_UDP_PATH, state == State.LIVE
                ? "The video connection was lost and did not come back."
                : "No direct UDP path to the phone. A firewall, or a network without a TURN relay, may block video.");
        tearDown(cause, reason, current.requestId, cause);
    }

    /**
     * Moves to STOPPING and orders the release.
     * @param cause the error that ends the stream, or {@code null} for a wanted end
     * @param reason for the log
     * @param requestId the request that caused the end, for the log
     * @param answerToStart answer for the start, if it still waits for one
     */
    private void tearDown(Error cause, String reason, String requestId, Error answerToStart) {
        timer.cancel();
        error = cause;
        moveTo(State.STOPPING, reason, requestId);
        current.answer(answerToStart);
        actions.close();
    }

    private void cancelNext() {
        if (next == null) return;
        Start cancelled = next;
        next = null;
        cancelled.answer(stoppedEarly());
    }

    /** True while something is open or opening, and not yet stopping. */
    private boolean isActive() {
        return state == State.STARTING || isRunning();
    }

    private void moveTo(State to, String reason, String requestId) {
        MediaLog.i(COMPONENT, requestId, state + " -> " + to + " (" + reason + ")");
        state = to;
        actions.onStateChanged();
    }

    private static Error notOwner() {
        return MediaException.error(ErrorCode.ERROR_CODE_BUSY, "Another operator is using the stream.");
    }

    private static Error inTransition() {
        return MediaException.error(ErrorCode.ERROR_CODE_BUSY,
                "The stream is starting or stopping. Try again in a moment.");
    }

    private static Error stoppedEarly() {
        return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream was stopped before it was ready.");
    }
}
