package com.github.nikipo.ussoi.browse;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;

import com.google.protobuf.InvalidProtocolBufferException;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.BrowseAccess;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseReply;
import ussoi.v1.BrowseRequest;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Folder;
import ussoi.v1.Notification;

/** One admin looking at this phone, over one socket, used once. A thread of its own answers one request after the other. */
final class BrowseRun {

    /** Called on the thread of the session. */
    interface Listener {
        void onOpen();

        /** Always, once everything is released. @param problem why it did not open, or empty */
        void onEnd(String problem);
    }

    /** Gives the source a way to send notifications that come later. */
    interface SourceFactory {
        BrowseSource create(java.util.function.Consumer<Notification> later);
    }

    private interface Job {
        void run() throws IOException, InterruptedException;
    }

    private static final int MAX_REQUESTS = 16;
    /** Notifications and refused requests too. More means that nobody reads any more. */
    private static final int MAX_JOBS = 500;
    private static final int MAX_QUEUED = 32 * 1024;

    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final BlockingQueue<Job> jobs = new LinkedBlockingQueue<>();
    private final AtomicInteger waitingRequests = new AtomicInteger();
    private final OwnSocket socket = new OwnSocket(this::onMessage, () -> jobs.add(() -> { }));
    private final BrowseSource source;
    private volatile BrowseAccess access;
    private volatile int newestFolder;
    private BrowseAccess sentAccess;

    BrowseRun(SourceFactory sources, BrowseAccess access, Function<ServerSocket.Listener, ServerSocket> connector,
              Listener listener) {
        this.access = access;
        this.connector = connector;
        this.listener = listener;
        source = sources.create(notification -> add(() -> {
            if (this.access.getNotifications() == BrowseAccess.State.STATE_READY) {
                send(BrowseMessage.newBuilder().setNotification(notification));
            }
        }));
    }

    void start() {
        new Thread(this::run, "browse").start();
    }

    /** Returns at once. The thread of the session sees it within a moment and releases everything. */
    void close() {
        socket.end();
    }

    void setAccess(BrowseAccess next) {
        if (next.equals(access)) return;
        access = next;
        add(this::sendAccess);
    }

    private void run() {
        String problem = "";
        boolean open = false;
        try {
            socket.open(connector);
            sendAccess();
            open = true;
            listener.onOpen();
            while (!socket.isOver()) jobs.take().run();
        } catch (IOException e) {
            if (!open) problem = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            source.close();
            socket.release(true);
            listener.onEnd(problem);
        }
    }

    private void add(Job job) {
        if (jobs.size() >= MAX_JOBS) socket.end();
        else jobs.add(job);
    }

    private void onMessage(ByteString bytes) {
        BrowseRequest request;
        try {
            BrowseMessage message = BrowseMessage.parseFrom(bytes.toByteArray());
            if (!message.hasRequest()) return;
            request = message.getRequest();
        } catch (InvalidProtocolBufferException e) {
            socket.end();
            return;
        }
        if (waitingRequests.get() >= MAX_REQUESTS) {
            add(() -> refuse(request, Protocol.errorOf(ErrorCode.ERROR_CODE_BUSY,
                    "Too many requests are waiting for the phone. Try again shortly.")));
            return;
        }
        waitingRequests.incrementAndGet();
        if (request.hasListFolder()) newestFolder = request.getId();
        add(() -> {
            waitingRequests.decrementAndGet();
            answer(request);
        });
    }

    private void answer(BrowseRequest request) throws IOException, InterruptedException {
        Error refused = refusal(request);
        if (refused != null) {
            refuse(request, refused);
            return;
        }
        Answer answer = new Answer(request);
        try {
            source.read(request, answer);
            if (!answer.finished && !socket.isOver()) {
                answer.send(BrowseReply.newBuilder().setFolder(Folder.getDefaultInstance()), true);
            }
        } catch (BrowseException e) {
            refuse(request, Protocol.errorOf(e.code, e.getMessage()));
        } catch (RuntimeException e) {
            // Without its text, which may hold what was read.
            AppLog.w("browse", request.getWhatCase() + " failed: " + e.getClass().getSimpleName());
            refuse(request, Protocol.errorOf(ErrorCode.ERROR_CODE_INTERNAL, "The phone could not read this."));
        }
    }

    /** Null if the request is allowed. */
    private Error refusal(BrowseRequest request) {
        switch (request.getWhatCase()) {
            case LIST_FOLDER:
                return refusal(access.getFiles(), "Files");
            case LIST_CONVERSATIONS:
            case LIST_MESSAGES:
                return refusal(access.getMessages(), "Messages");
            case LIST_NOTIFICATIONS:
                return refusal(access.getNotifications(), "Notifications");
            case LIST_CONTACTS:
                return refusal(access.getContacts(), "Contacts");
            default:
                return Protocol.errorOf(ErrorCode.ERROR_CODE_UNSUPPORTED,
                        "This version of the phone app does not know that request.");
        }
    }

    static Error refusal(BrowseAccess.State state, String what) {
        if (state == BrowseAccess.State.STATE_READY) return null;
        return Protocol.errorOf(ErrorCode.ERROR_CODE_PERMISSION, state == BrowseAccess.State.STATE_NO_PERMISSION
                ? "Android does not allow this yet. Open the settings of the app on the phone: \"" + what + "\" says what is missing."
                : "This is off on the phone. Turn on \"" + what + "\" in the settings of the app.");
    }

    private void refuse(BrowseRequest request, Error error) throws IOException, InterruptedException {
        send(BrowseMessage.newBuilder().setReply(BrowseReply.newBuilder().setId(request.getId()).setLast(true).setError(error)));
    }

    private void sendAccess() throws IOException, InterruptedException {
        BrowseAccess now = access;
        if (now.equals(sentAccess)) return;
        sentAccess = now;
        send(BrowseMessage.newBuilder().setAccess(now));
    }

    private void send(BrowseMessage.Builder message) throws IOException, InterruptedException {
        socket.send(ByteString.of(message.build().toByteArray()), MAX_QUEUED);
    }

    private final class Answer implements BrowseSource.Sink {
        private final BrowseRequest request;
        private boolean finished;

        Answer(BrowseRequest request) {
            this.request = request;
        }

        @Override
        public boolean isWanted() {
            return !socket.isOver() && (!request.hasListFolder() || newestFolder == request.getId());
        }

        @Override
        public void send(BrowseReply.Builder part, boolean last) throws IOException, InterruptedException {
            finished = last;
            BrowseRun.this.send(BrowseMessage.newBuilder().setReply(part.setId(request.getId()).setLast(last)));
        }
    }
}
