package com.github.nikipo.ussoi.service;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.github.nikipo.ussoi.control.ConnectionFsm.State;

/** What the UI shows about the service. A notice board only: nothing in the session reads it. */
public final class SessionStatus {

    private static final MutableLiveData<SessionStatus> CURRENT =
            new MutableLiveData<>(new SessionStatus(State.STOPPED, ""));

    public final State state;
    /** The last problem in plain words, or empty. */
    public final String problem;

    private SessionStatus(State state, String problem) {
        this.state = state;
        this.problem = problem;
    }

    public static LiveData<SessionStatus> current() {
        return CURRENT;
    }

    static void publish(State state, String problem) {
        CURRENT.postValue(new SessionStatus(state, problem));
    }

    public boolean isRunning() {
        return state != State.STOPPED && state != State.REJECTED;
    }
}
