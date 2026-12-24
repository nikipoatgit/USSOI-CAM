package com.github.nikipo.ussoi.service;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.github.nikipo.ussoi.control.ConnectionFsm.State;

import ussoi.v1.DeviceState;

/**
 * What the UI shows about the service. A notice board only: nothing in the session reads it.
 * Immutable. {@link UssoiService} publishes a new one after every change, and the screens observe {@link #current}.
 */
public final class SessionStatus {

    private static final MutableLiveData<SessionStatus> CURRENT =
            new MutableLiveData<>(new SessionStatus(State.STOPPED, "", DeviceState.getDefaultInstance()));

    public final State state;
    /** The last problem in plain words, or empty. */
    public final String problem;

    /** Stream, recording and tunnels. */
    public final DeviceState device;

    private SessionStatus(State state, String problem, DeviceState device) {
        this.state = state;
        this.problem = problem;
        this.device = device;
    }

    /** The latest status. It starts as STOPPED and is never {@code null}. */
    public static LiveData<SessionStatus> current() {
        return CURRENT;
    }

    /** Shows a new status. Observers get it a moment later on the main thread. */
    static void publish(State state, String problem, DeviceState device) {
        CURRENT.postValue(new SessionStatus(state, problem, device));
    }

    /** True from the start until the session has ended, also while it is stopping. */
    public boolean isRunning() {
        return state != State.STOPPED;
    }
}
