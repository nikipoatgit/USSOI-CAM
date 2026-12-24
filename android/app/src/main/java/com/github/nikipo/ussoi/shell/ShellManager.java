package com.github.nikipo.ussoi.shell;

import android.content.Context;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.control.RequestRouter;
import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;

import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import ussoi.v1.ErrorCode;
import ussoi.v1.Response;

/**
 * The shell an admin may open, if the user of this phone allows it. One at a time. Control thread only.
 * {@code control.Session} creates one, and {@link RequestRouter} calls it for {@code open_shell}. A new shell ends the
 * old one.
 */
public final class ShellManager implements RequestRouter.ShellHandler {

    private final Scheduler control;
    private final BooleanSupplier allowed;
    private final Terminal.Launcher launcher;
    private final BiFunction<String, ServerSocket.Listener, ServerSocket> connector;
    private final Runnable onChange;
    /** The shell, also while it opens, or {@code null}. */
    private ShellSession current;
    /** The current shell is connected. */
    private boolean open;

    /**
     * @param allowed   asked again while a shell is open
     * @param connector opens the socket for a shell id
     * @param onChange  a shell was opened or ended
     */
    public ShellManager(Context context, Scheduler control, BooleanSupplier allowed,
                       BiFunction<String, ServerSocket.Listener, ServerSocket> connector, Runnable onChange) {
        this(control, allowed, () -> ShellProcess.start(context), connector, onChange);
    }

    /** For tests, which have their own terminal. */
    ShellManager(Scheduler control, BooleanSupplier allowed, Terminal.Launcher launcher,
                BiFunction<String, ServerSocket.Listener, ServerSocket> connector, Runnable onChange) {
        this.control = control;
        this.allowed = allowed;
        this.launcher = launcher;
        this.connector = connector;
        this.onChange = onChange;
    }

    @Override
    public void open(String shellId, Consumer<Response> reply) {
        if (!allowed.getAsBoolean()) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_ANDROID_PERMISSION,
                    "The remote shell is off on this phone. Turn on \"Allow remote shell\" in the settings of the app."));
            return;
        }
        close();
        Joined events = new Joined(reply);
        events.session = new ShellSession(launcher, listener -> connector.apply(shellId, listener), events);
        current = events.session;
        current.start();
    }

    public boolean isOpen() {
        return open;
    }

    /**
     * Called regularly while connected, so that turning the setting off ends an open shell.
     *
     * @param slowLink true to send output slowly, because something more urgent waits for the network
     */
    public void check(boolean slowLink) {
        if (current == null) return;
        current.setSlowLink(slowLink);
        if (allowed.getAsBoolean()) return;
        AppLog.i("shell", "No longer allowed on this phone");
        close();
    }

    /** Ends the shell, if there is one. Returns at once; its thread releases everything. */
    public void close() {
        if (current == null) return;
        current.close();
        current = null;
        setOpen(false);
    }

    /** Calls {@link #onChange} if the result of {@link #isOpen} changes. */
    private void setOpen(boolean now) {
        if (open == now) return;
        open = now;
        AppLog.i("shell", now ? "Opened" : "Ended");
        onChange.run();
    }

    /**
     * Brings the events of one shell to the control thread and answers its request exactly once. An old shell may still
     * end after a new one has begun, so the session is compared with the current one.
     */
    private final class Joined implements ShellSession.Listener {
        private final Consumer<Response> reply;
        private ShellSession session;
        private boolean answered;

        Joined(Consumer<Response> reply) {
            this.reply = reply;
        }

        @Override
        public void onOpen() {
            control.post(() -> {
                if (session != current) return;
                answered = true;
                setOpen(true);
                reply.accept(Protocol.ok());
            });
        }

        @Override
        public void onEnd(String problem) {
            control.post(() -> {
                if (!problem.isEmpty()) AppLog.w("shell", problem);
                if (!answered) {
                    answered = true;
                    reply.accept(Protocol.error(ErrorCode.ERROR_CODE_INTERNAL,
                            problem.isEmpty() ? "The shell ended before it was ready." : problem));
                }
                if (session != current) return;
                current = null;
                setOpen(false);
            });
        }
    }
}
