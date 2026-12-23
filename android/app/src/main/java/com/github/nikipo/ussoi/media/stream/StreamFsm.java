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
 * Who owns the stream and what it is doing. Every end, wanted or not, passes through STOPPING, so
 * OFF and FAILED always mean that nothing is left open. Not thread-safe: one thread calls it.
 */
final class StreamFsm {
    public enum State {OFF, STARTING, WAITING_PEER, LIVE, STOPPING, FAILED}

    private static final String COMPONENT = "stream";
    static final long CONNECT_TIMEOUT_MS = 15_000;
    static final long RECOVER_TIMEOUT_MS = 10_000;

    public interface Actions {
        /** Open camera and encoder, then call {@link #opened} or {@link #fail}. */
        void open(Start start);

        /** Release everything, also a half-finished open, then call {@link #closed}. */
        void close();

        void onStateChanged();
    }

    public interface Timer {
        /** Replaces a timer that is already running. */
        void start(long delayMs, Runnable task);

        void cancel();
    }

    public static final class Start {
        public final String peerId;
        public final String requestId;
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

        private void answer(Error error) {
            if (answered) return;
            answered = true;
            reply.done(error);
        }
    }

    private final Actions actions;
    private final Timer timer;
    private final List<Completion> stopReplies = new ArrayList<>();
    private State state = State.OFF;
    private Start current;
    private Start next;
    private Error error;
    private boolean recovering;

    public StreamFsm(Actions actions, Timer timer) {
        this.actions = actions;
        this.timer = timer;
    }

    public State state() {
        return state;
    }

    /** Null in OFF and FAILED. */
    public Start current() {
        return current;
    }

    /** Set only in FAILED. */
    public Error error() {
        return state == State.FAILED ? error : null;
    }

    public boolean isRunning() {
        return state == State.WAITING_PEER || state == State.LIVE;
    }

    /** Null when this browser may change the stream now, otherwise why not. */
    public Error refusal(String peerId) {
        if (state == State.OFF || state == State.FAILED) {
            return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream is not running.");
        }
        if (!current.peerId.equals(peerId)) return notOwner();
        if (!isRunning()) return inTransition();
        return null;
    }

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

    public void peerGone(String peerId) {
        if (next != null && next.peerId.equals(peerId)) cancelNext();
        if (isActive() && current.peerId.equals(peerId)) {
            tearDown(null, "owner disconnected", current.requestId, stoppedEarly());
        }
    }

    /** Stops whoever owns the stream. */
    public void shutdown() {
        cancelNext();
        if (isActive()) tearDown(null, "shutdown", current.requestId, stoppedEarly());
    }

    public void opened() {
        if (state != State.STARTING) return;
        timer.start(CONNECT_TIMEOUT_MS, () -> failNoPath("no connection within 15 s"));
        moveTo(State.WAITING_PEER, "camera and encoder ready", current.requestId);
        current.answer(null);
    }

    public void connected() {
        if (state == State.WAITING_PEER) {
            timer.cancel();
            moveTo(State.LIVE, "peer connected", current.requestId);
        } else if (state == State.LIVE && recovering) {
            recovering = false;
            timer.cancel();
            MediaLog.i(COMPONENT, current.requestId, "connection recovered");
        }
    }

    public void disconnected() {
        if (state != State.LIVE || recovering) return;
        recovering = true;
        timer.start(RECOVER_TIMEOUT_MS, () -> failNoPath("disconnected for 10 s"));
        MediaLog.w(COMPONENT, current.requestId, "connection interrupted, waiting for it to recover", null);
    }

    public void connectionFailed() {
        failNoPath("ICE failed");
    }

    public void fail(Error cause) {
        if (isActive()) {
            tearDown(cause, cause.getCode() + ": " + cause.getMessage(), current.requestId, cause);
        }
    }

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

    private void failNoPath(String reason) {
        if (!isRunning()) return;
        Error cause = MediaException.error(ErrorCode.ERROR_CODE_NO_UDP_PATH, state == State.LIVE
                ? "The video connection was lost and did not come back."
                : "No direct UDP path to the phone. A firewall, or a network without a TURN relay, may block video.");
        tearDown(cause, reason, current.requestId, cause);
    }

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
