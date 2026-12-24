package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.control.RequestRouter;
import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import ussoi.v1.BrowseAccess;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Response;

/**
 * What an admin may look at, if the user of this phone allows it: files, messages, notifications and contacts. One
 * session at a time, and a few downloads, which go on without it. Control thread only.
 * {@code control.Session} creates one, and {@link RequestRouter} calls it for {@code open_browse} and
 * {@code open_download}. While anything is open it asks for the access again on every tick, so that a switch counts at
 * once.
 */
public final class RemoteBrowse implements RequestRouter.Browse {

    /** Downloads at the same time. More are refused with {@code BUSY}. */
    static final int MAX_DOWNLOADS = 3;
    /** How often the access and the link are looked at. */
    private static final long TICK_MS = 500;

    private final Scheduler control;
    private final Supplier<BrowseAccess> access;
    private final BooleanSupplier slowLink;
    private final BrowseRun.SourceFactory sources;
    private final SharedFiles files;
    private final BiFunction<String, ServerSocket.Listener, ServerSocket> browseSockets;
    private final BiFunction<String, ServerSocket.Listener, ServerSocket> downloadSockets;
    private final Runnable onChange;
    private final List<DownloadRun> downloads = new ArrayList<>();
    /** The session, also while it opens, or {@code null}. */
    private BrowseRun current;
    /** The current session is connected. */
    private boolean sessionOpen;
    /** What {@link #onChange} was told last. */
    private boolean open;
    /** A tick is planned. */
    private boolean ticking;

    /**
     * @param slowLink        whether something more urgent waits for the network
     * @param browseSockets   opens the socket for a browse id
     * @param downloadSockets opens the socket for a download id
     * @param onChange        {@link #isOpen} changed
     */
    public RemoteBrowse(Context context, Settings settings, Scheduler control, BooleanSupplier slowLink,
                        BiFunction<String, ServerSocket.Listener, ServerSocket> browseSockets,
                        BiFunction<String, ServerSocket.Listener, ServerSocket> downloadSockets, Runnable onChange) {
        this(control, () -> PhoneAccess.of(context, settings), slowLink, SharedFiles.of(context),
                later -> new PhoneSource(context, settings, SharedFiles.of(context), later),
                browseSockets, downloadSockets, onChange);
    }

    /** For tests, which have their own access and data. */
    RemoteBrowse(Scheduler control, Supplier<BrowseAccess> access, BooleanSupplier slowLink, SharedFiles files,
                 BrowseRun.SourceFactory sources, BiFunction<String, ServerSocket.Listener, ServerSocket> browseSockets,
                 BiFunction<String, ServerSocket.Listener, ServerSocket> downloadSockets, Runnable onChange) {
        this.control = control;
        this.access = access;
        this.slowLink = slowLink;
        this.files = files;
        this.sources = sources;
        this.browseSockets = browseSockets;
        this.downloadSockets = downloadSockets;
        this.onChange = onChange;
    }

    @Override
    public void open(String browseId, Consumer<Response> reply) {
        BrowseAccess now = access.get();
        if (isOff(now.getFiles()) && isOff(now.getMessages()) && isOff(now.getNotifications()) && isOff(now.getContacts())) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_PERMISSION,
                    "Phone data is off on this phone. Turn on what you need under \"Phone data\" in the settings of the app."));
            return;
        }
        closeSession();
        Joined events = new Joined(reply);
        events.run = new BrowseRun(sources, now, listener -> browseSockets.apply(browseId, listener), events);
        current = events.run;
        current.start();
        watch();
    }

    /** A missing permission is not off: the browser then shows what is missing. */
    private static boolean isOff(BrowseAccess.State state) {
        return state == BrowseAccess.State.STATE_OFF;
    }

    @Override
    public void download(String downloadId, String path, Consumer<Response> reply) {
        Error refused = BrowseRun.refusal(access.get().getFiles(), "Files");
        if (refused == null && downloads.size() >= MAX_DOWNLOADS) {
            refused = Protocol.errorOf(ErrorCode.ERROR_CODE_BUSY,
                    MAX_DOWNLOADS + " downloads from this phone are running. Try again when one is finished.");
        }
        if (refused != null) {
            reply.accept(Protocol.error(refused));
            return;
        }
        Download events = new Download(reply);
        events.run = new DownloadRun(files, path, listener -> downloadSockets.apply(downloadId, listener), events);
        downloads.add(events.run);
        events.run.start();
        watch();
    }

    /** While a session or a download is open. */
    public boolean isOpen() {
        return open;
    }

    /** Plans the next tick, unless there is one. Runs also without a control connection, because downloads do. */
    private void watch() {
        if (ticking) return;
        ticking = true;
        control.after(TICK_MS, this::tick);
    }

    /**
     * Passes the access to the session and the link to the downloads. Ends downloads when files are no longer allowed.
     * Stops by itself when nothing is open.
     */
    private void tick() {
        ticking = false;
        if (current == null && downloads.isEmpty()) return;
        BrowseAccess now = access.get();
        if (current != null) current.setAccess(now);
        boolean slow = slowLink.getAsBoolean();
        boolean allowed = now.getFiles() == BrowseAccess.State.STATE_READY;
        for (DownloadRun download : downloads) {
            if (allowed) download.tick(slow);
            else download.close();
        }
        watch();
    }

    /** Ends the session, because the control connection ended. Downloads go on. */
    public void closeSession() {
        if (current == null) return;
        current.close();
        current = null;
        sessionOpen = false;
        update();
    }

    /** Ends the session and all downloads. They release everything on their own threads. */
    public void close() {
        closeSession();
        for (DownloadRun download : downloads) download.close();
    }

    /** Calls {@link #onChange} if the result of {@link #isOpen} changes. */
    private void update() {
        boolean now = sessionOpen || !downloads.isEmpty();
        if (open == now) return;
        open = now;
        AppLog.i("browse", now ? "Opened" : "Ended");
        onChange.run();
    }

    /**
     * Brings the events of one session to the control thread and answers its request exactly once. An old session may
     * still end after a new one has begun, so the run is compared with the current one.
     */
    private final class Joined implements BrowseRun.Listener {
        private final Consumer<Response> reply;
        private BrowseRun run;
        private boolean answered;

        Joined(Consumer<Response> reply) {
            this.reply = reply;
        }

        @Override
        public void onOpen() {
            control.post(() -> {
                if (run != current) return;
                answered = true;
                sessionOpen = true;
                update();
                reply.accept(Protocol.ok());
            });
        }

        @Override
        public void onEnd(String problem) {
            control.post(() -> {
                if (!answered) {
                    answered = true;
                    reply.accept(Protocol.error(ErrorCode.ERROR_CODE_INTERNAL,
                            problem.isEmpty() ? "It ended before it was ready." : problem));
                }
                if (run != current) return;
                current = null;
                sessionOpen = false;
                update();
            });
        }
    }

    /** Brings the events of one download to the control thread and answers its request exactly once. */
    private final class Download implements DownloadRun.Listener {
        private final Consumer<Response> reply;
        private DownloadRun run;
        private boolean answered;

        Download(Consumer<Response> reply) {
            this.reply = reply;
        }

        @Override
        public void onOpen() {
            control.post(() -> {
                answered = true;
                update();
                reply.accept(Protocol.ok());
            });
        }

        @Override
        public void onEnd(Error problem) {
            control.post(() -> {
                AppLog.i("browse", problem == null ? "A download is complete" : "A download failed: " + problem.getCode());
                if (!answered) {
                    reply.accept(Protocol.error(problem != null ? problem
                            : Protocol.errorOf(ErrorCode.ERROR_CODE_INTERNAL, "It ended before it was ready.")));
                }
                downloads.remove(run);
                update();
            });
        }
    }
}
