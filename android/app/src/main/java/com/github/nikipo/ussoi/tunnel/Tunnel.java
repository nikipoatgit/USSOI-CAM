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

/** One selected serial device: runs its state machine and answers the requests about it. Control thread only. */
final class Tunnel {

    interface AttemptFactory {
        TunnelAttempt create(TunnelAttempt previous, TunnelAttempt.Listener listener);
    }

    interface Listener {
        void onChanged(Tunnel tunnel, Error error);
    }

    /** Below the server's 10 s limit, so that the operator gets the better explanation. */
    private static final long ANSWER_LIMIT_MS = 9_000;

    final TunnelConfig config;
    private final Scheduler scheduler;
    private final AttemptFactory attempts;
    private final Listener listener;
    private final TunnelFsm fsm;
    private final List<Consumer<Response>> waiting = new ArrayList<>();
    private TunnelAttempt attempt;
    private Scheduler.Task retryTimer;
    private Error error;

    Tunnel(TunnelConfig config, Scheduler scheduler, AttemptFactory attempts, Listener listener) {
        this.config = config;
        this.scheduler = scheduler;
        this.attempts = attempts;
        this.listener = listener;
        fsm = new TunnelFsm(config.id, new Effects(), new Backoff(1_000, 5_000, Math::random));
    }

    /** Answers when the tunnel is open or the first try has failed. */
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

    void stop(String requestId) {
        fsm.stop(requestId);
    }

    void networkChanged() {
        fsm.networkChanged(Error.newBuilder().setCode(ErrorCode.ERROR_CODE_DEVICE_OFFLINE)
                .setMessage("The phone changed network, so the tunnel reconnects. Data on the way may be lost.").build());
    }

    void retryNow() {
        fsm.retryNow();
    }

    String requestId() {
        return fsm.requestId();
    }

    /** The newest attempt, possibly still releasing its device; null if there never was one. */
    TunnelAttempt lastAttempt() {
        return attempt;
    }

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

    private void answer(Response response) {
        List<Consumer<Response>> replies = new ArrayList<>(waiting);
        waiting.clear();
        for (Consumer<Response> reply : replies) reply.accept(response);
    }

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
