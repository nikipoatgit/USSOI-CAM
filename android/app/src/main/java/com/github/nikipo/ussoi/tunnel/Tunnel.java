package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.control.Backoff;
import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.control.Scheduler;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Response;
import ussoi.v1.TunnelState;

/**
 * One selected serial device: runs its state machine and answers the requests about it. Control thread only.
 * {@link TunnelManager} makes one for each {@link TunnelConfig} at the start of a session. It lives as long as the
 * session and makes a new {@link TunnelAttempt} for each try.
 */
final class Tunnel {

    /** Makes the attempts. Tests use it to put in a fake serial device. */
    interface AttemptFactory {
        /** @param previous the attempt before, which may still hold the device, or null */
        TunnelAttempt create(TunnelAttempt previous, TunnelAttempt.Listener listener);
    }

    /** Hears every change of state. */
    interface Listener {
        /** @param error why the tunnel is retrying or failed; otherwise null */
        void onChanged(Tunnel tunnel, Error error);
    }

    /**
     * How long a start may stay without an answer. Below the server's 10 s limit, so that the operator gets the better
     * explanation.
     */
    private static final long ANSWER_LIMIT_MS = 9_000;

    final TunnelConfig config;
    private final Scheduler scheduler;
    private final AttemptFactory attempts;
    private final Listener listener;
    private final TunnelFsm fsm;
    /** Start requests that have no answer yet. */
    private final List<Consumer<Response>> waiting = new ArrayList<>();
    private TunnelAttempt attempt;
    private Scheduler.Task retryTimer;
    /** Why the tunnel is retrying or failed; otherwise null. */
    private Error error;

    Tunnel(TunnelConfig config, Scheduler scheduler, AttemptFactory attempts, Listener listener) {
        this.config = config;
        this.scheduler = scheduler;
        this.attempts = attempts;
        this.listener = listener;
        fsm = new TunnelFsm(config.id, new Effects(), new Backoff(1_000, 5_000, Math::random));
    }

    /**
     * Opens the tunnel. Answers when the tunnel is open or the first try has failed, at the latest after
     * {@link #ANSWER_LIMIT_MS}. After an error the tunnel may still be trying.
     *
     * @param reply gets exactly one answer
     */
    void start(String requestId, Consumer<Response> reply) {
        if (fsm.state() == TunnelFsm.State.OPEN) {
            reply.accept(Protocol.ok());
            return;
        }
        Scheduler.Task[] limit = new Scheduler.Task[1];
        Consumer<Response> once = response -> {
            limit[0].cancel();
            reply.accept(response);
        };
        limit[0] = scheduler.after(ANSWER_LIMIT_MS, () -> {
            waiting.remove(once);
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_TIMEOUT,
                    config.name + " is still connecting. Its state shows when it opens."));
        });
        waiting.add(once);
        fsm.start(requestId);
    }

    /** Closes the tunnel. The device is released later: wait for {@link #lastAttempt}. */
    void stop(String requestId) {
        fsm.stop(requestId);
    }

    /** Starts again over the new network, if the tunnel is open or opening. */
    void networkChanged() {
        fsm.networkChanged(Error.newBuilder().setCode(ErrorCode.ERROR_CODE_DEVICE_OFFLINE)
                .setMessage("The phone changed network, so the tunnel reconnects. Data on the way may be lost.").build());
    }

    /** Tries again at once instead of waiting, if the tunnel is retrying. */
    void retryNow() {
        fsm.retryNow();
    }

    /** The request that last started or stopped the tunnel; empty if there was none. */
    String requestId() {
        return fsm.requestId();
    }

    /** The newest attempt, possibly still releasing its device; null if there never was one. */
    TunnelAttempt lastAttempt() {
        return attempt;
    }

    /** The state as it is sent to the server. */
    TunnelState state() {
        TunnelState.Builder state = TunnelState.newBuilder()
                .setTunnelId(config.id)
                .setName(config.name)
                .setKind(config.kind)
                .setPhase(phase());
        if (error != null) state.setError(error);
        return state.build();
    }

    private TunnelState.Phase phase() {
        switch (fsm.state()) {
            case OPENING:
                return TunnelState.Phase.PHASE_OPENING;
            case OPEN:
                return TunnelState.Phase.PHASE_OPEN;
            case RETRYING:
                return TunnelState.Phase.PHASE_RETRYING;
            case FAILED:
                return TunnelState.Phase.PHASE_FAILED;
            default:
                return TunnelState.Phase.PHASE_CLOSED;
        }
    }

    /** Gives the same answer to all start requests that wait. */
    private void answer(Response response) {
        List<Consumer<Response>> replies = new ArrayList<>(waiting);
        waiting.clear();
        for (Consumer<Response> reply : replies) reply.accept(response);
    }

    /** Does the work for the state machine and brings the results of the attempts back to the control thread. */
    private final class Effects implements TunnelFsm.Effects {
        private boolean attemptRunning;

        @Override
        public void open(int generation) {
            attempt = attempts.create(attempt, new TunnelAttempt.Listener() {
                @Override
                public void onOpen() {
                    scheduler.post(() -> fsm.opened(generation));
                }

                @Override
                public void onEnd(Error reason, boolean retry) {
                    scheduler.post(() -> {
                        if (retry) fsm.lost(generation, reason);
                        else fsm.failed(generation, reason);
                    });
                }
            });
            attemptRunning = true;
            attempt.start();
        }

        @Override
        public void close() {
            if (!attemptRunning) return;
            attemptRunning = false;
            attempt.close();
        }

        @Override
        public void startRetryTimer(int generation, long delayMs) {
            retryTimer = scheduler.after(delayMs, () -> fsm.retryTimerFired(generation));
        }

        @Override
        public void cancelRetryTimer() {
            if (retryTimer != null) retryTimer.cancel();
        }

        @Override
        public void onState(TunnelFsm.State state, Error reason) {
            error = reason;
            listener.onChanged(Tunnel.this, reason);
            switch (state) {
                case OPEN:
                    answer(Protocol.ok());
                    break;
                case RETRYING:
                    answer(Protocol.error(reason.toBuilder()
                            .setMessage(reason.getMessage() + " The phone keeps trying until you stop the tunnel.")
                            .build()));
                    break;
                case FAILED:
                    answer(Protocol.error(reason));
                    break;
                case CLOSED:
                    answer(Protocol.error(ErrorCode.ERROR_CODE_INVALID_STATE,
                            config.name + " was stopped before it opened."));
                    break;
                default:
            }
        }
    }
}
