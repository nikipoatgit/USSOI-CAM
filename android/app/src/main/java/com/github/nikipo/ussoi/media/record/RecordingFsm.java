package com.github.nikipo.ussoi.media.record;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * What the recording of one camera is doing. It knows nothing about the stream or other cameras. Every end passes
 * through STOPPING, where the file is finalised. Not thread-safe: one thread calls it.
 * {@link RecordingService} owns one for each camera and does the work through {@link Actions}. Events that do not fit the state are
 * ignored.
 */
final class RecordingFsm {
    /**
     * OFF and FAILED mean that nothing is open and a recording may start. FAILED also keeps the error, until the next
     * start or stop. WAITING: the camera was unplugged. Its file is closed or being closed, and a new one starts with
     * {@link #resume}.
     */
    public enum State {OFF, STARTING, ON, WAITING, STOPPING, FAILED}

    /** The work behind the transitions. Tests put a fake here. */
    public interface Actions {
        /** Open the file, encoder and camera, then call {@link #opened} or {@link #fail}. */
        void open();

        /** Finalise the file and release everything, then call {@link #closed}. */
        void close();

        /** Called after every transition, before the waiting requests are answered. */
        void onStateChanged();
    }

    private final Actions actions;
    private final List<Completion> stopReplies = new ArrayList<>();
    private State state = State.OFF;
    private String requestId = "";
    /** The start request that waits for an answer, or {@code null}. */
    private Completion startReply;
    /** Why the recording ends or ended, or {@code null} if somebody stopped it. */
    private Error error;
    /** WAITING began, and {@link Actions#close} is not done yet. */
    private boolean closing;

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

    /** Why the recording failed. {@code null} in every other state. */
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
            case WAITING:
                return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "A recording is already running.");
            default:
                return MediaException.error(ErrorCode.ERROR_CODE_BUSY,
                        "The recording is starting or stopping. Try again in a moment.");
        }
    }

    /** Starts a recording. The reply comes when it runs or has failed, or at once with the {@link #refusal}. */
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

    /**
     * Stops the recording. The reply comes when the file is closed. Several requests may wait for the same end.
     * Without a recording the reply is a success, and FAILED becomes OFF.
     */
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

    /**
     * Ends the recording although nobody asked for it. There is nobody to answer.
     *
     * @param reason for the log
     */
    public void cancel(String reason) {
        if (isActive()) tearDown(null, reason, requestId);
    }

    /** Reports that the recording runs, after {@link Actions#open}. */
    public void opened() {
        if (state != State.STARTING) return;
        moveTo(State.ON, "recording", requestId);
        answerStart(null);
    }

    /**
     * The camera was unplugged. A recording that ran closes its file and waits for the camera. One that is starting for
     * the first time fails instead, because somebody waits for the answer.
     */
    public void cameraLost(Error cause) {
        if (startReply != null) {
            fail(cause);
        } else if (state == State.STARTING || state == State.ON) {
            closing = true;
            moveTo(State.WAITING, cause.getMessage(), requestId);
            actions.close();
        }
    }

    /** The camera is back. Does nothing unless the recording waits for it and its last file is closed. */
    public void resume() {
        if (state != State.WAITING || closing) return;
        moveTo(State.STARTING, "camera is back", requestId);
        actions.open();
    }

    /** Ends the recording because of an error. What was recorded so far is still finalised. */
    public void fail(Error cause) {
        if (state != State.STARTING && state != State.ON) return;
        tearDown(cause, cause.getCode() + ": " + cause.getMessage(), requestId);
    }

    /**
     * Reports that everything is released, after {@link Actions#close}. An error that ended the recording leads to
     * FAILED, unless somebody asked for a stop meanwhile and the file is complete. A recording that waits for its camera
     * goes on waiting, unless its file could not be completed.
     *
     * @param finaliseError why the file could not be completed, or {@code null}
     */
    public void closed(Error finaliseError) {
        closing = false;
        if (state == State.WAITING && finaliseError != null) {
            error = finaliseError;
            moveTo(State.FAILED, error.getMessage(), requestId);
        }
        if (state != State.STOPPING) return;
        if (error == null) error = finaliseError;
        List<Completion> replies = new ArrayList<>(stopReplies);
        stopReplies.clear();
        boolean stopWorked = finaliseError == null && (error == null || !replies.isEmpty());
        moveTo(stopWorked ? State.OFF : State.FAILED, stopWorked ? "file closed" : error.getMessage(), requestId);
        for (Completion reply : replies) reply.done(finaliseError);
    }

    /** Goes to STOPPING and starts closing. A start request that still waits gets its answer here. */
    private void tearDown(Error cause, String reason, String causeRequestId) {
        error = cause;
        boolean waiting = state == State.WAITING;
        moveTo(State.STOPPING, reason, causeRequestId);
        answerStart(cause != null ? cause : MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE,
                "The recording was stopped before it was ready."));
        if (!waiting) actions.close();
        else if (!closing) closed(null); // else it is closing already
    }

    private boolean isActive() {
        return state == State.STARTING || state == State.ON || state == State.WAITING;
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
