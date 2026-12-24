package com.github.nikipo.ussoi.ui;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.control.ConnectionFsm.State;

/** Connection states in plain words, for the screen and the notification. */
public final class ConnectionStateFormatter {

    private ConnectionStateFormatter() {
    }

    /** @return the string resource for the state */
    public static int of(State state) {
        switch (state) {
            case IDLE:
                return R.string.state_starting;
            case AUTHENTICATING:
                return R.string.state_authenticating;
            case CONNECTING:
                return R.string.state_connecting;
            case ONLINE:
                return R.string.state_online;
            case BACKOFF:
                return R.string.state_backoff;
            case STOPPING:
                return R.string.state_stopping;
            case REJECTED:
                return R.string.state_rejected;
            default:
                return R.string.state_stopped;
        }
    }
}
