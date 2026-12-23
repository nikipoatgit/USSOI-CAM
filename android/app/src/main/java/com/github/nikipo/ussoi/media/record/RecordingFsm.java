package com.github.nikipo.ussoi.media.record;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * What the recording is doing. It knows nothing about the stream. Every end passes through STOPPING,
 * where the file is finalised. Not thread-safe: one thread calls it.
 */
public final class RecordingFsm {
    public enum State {OFF, STARTING, ON, STOPPING, FAILED}

    public interface Actions {
        /** Open the file, encoder and camera, then call {@link #opened} or {@link #fail}. */
        void open();

        /** Finalise the file and release everything, then call {@link #closed}. */
        void close();

        void onStateChanged();
    }

    private final Actions actions;
    private final List<Completion> stopReplies = new ArrayList<>();
    private State state = State.OFF;
    private String requestId = "";
    private Completion startReply;
    private Error error;

    public RecordingFsm(Actions actions) {
        this.actions = actions;
    }

    public State state() {
        return state;
    }

    /** The request that started the current or last recording. */
    public String requestId() {
        return requestId;
    }

    /** Set only in FAILED. */
    public Error error() {
        return state == State.FAILED ? error : null;
    }

    /** Null when a recording may start now, otherwise why not. */
    public Error refusal() {
        switch (state) {
            case OFF:
            case FAILED:
                return null;
            case ON:
                return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "A recording is already running.");
            default:
                return MediaException.error(ErrorCode.ERROR_CODE_BUSY,
                        "The recording is starting or stopping. Try again in a moment.");
        }
    }

    public void start(String requestId, Completion reply) {
        Error refusal = refusal();
        if (refusal != null) {
            reply.done(refusal);
            return;
        }
        this.requestId = requestId;
        startReply = reply;
        error = null;
        moveTo(State.STARTING, "start requested", requestId);
        actions.open();
    }

    public void stop(String requestId, Completion reply) {
        switch (state) {
            case OFF:
                reply.done(null);
                break;
            case FAILED:
                moveTo(State.OFF, "stop requested", requestId);
                reply.done(null);
                break;
            case STOPPING:
                stopReplies.add(reply);
                break;
            default:
                stopReplies.add(reply);
                tearDown(null, "stop requested", requestId);
        }
    }

    public void shutdown() {
        if (state == State.STARTING || state == State.ON) tearDown(null, "shutdown", requestId);
    }

    public void opened() {
        if (state != State.STARTING) return;
        moveTo(State.ON, "recording", requestId);
        answerStart(null);
    }

    public void fail(Error cause) {
        if (state != State.STARTING && state != State.ON) return;
        tearDown(cause, cause.getCode() + ": " + cause.getMessage(), requestId);
    }

    /** @param finaliseError why the file could not be completed, or null */
    public void closed(Error finaliseError) {
        if (state != State.STOPPING) return;
        if (error == null) error = finaliseError;
        List<Completion> replies = new ArrayList<>(stopReplies);
        stopReplies.clear();
        boolean stopWorked = finaliseError == null && (error == null || !replies.isEmpty());
        moveTo(stopWorked ? State.OFF : State.FAILED, stopWorked ? "file closed" : error.getMessage(), requestId);
        for (Completion reply : replies) reply.done(finaliseError);
    }

    private void tearDown(Error cause, String reason, String causeRequestId) {
        error = cause;
        moveTo(State.STOPPING, reason, causeRequestId);
        answerStart(cause != null ? cause : MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE,
                "The recording was stopped before it was ready."));
        actions.close();
    }

    private void answerStart(Error result) {
        Completion reply = startReply;
        startReply = null;
        if (reply != null) reply.done(result);
    }

    private void moveTo(State to, String reason, String requestId) {
        MediaLog.i("recording", requestId, state + " -> " + to + " (" + reason + ")");
        state = to;
        actions.onStateChanged();
    }
}
