package com.github.nikipo.ussoi.browse;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;

import com.google.protobuf.InvalidProtocolBufferException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.BrowseAccess;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.FolderListing;
import ussoi.v1.Notification;

/**
 * One admin looking at this phone, over one socket, used once. A thread of its own answers one request after the other.
 * {@link BrowseManager} creates it and calls {@link #start} once. Requests, later notifications and changes of the
 * access all become jobs in one queue, so only that thread reads data and writes to the socket.
 */
final class BrowseSession {

    /** Called on the thread of the session. */
    interface Listener {
        /** The socket is open and the browser can send requests. */
        void onOpen();

        /**
         * Always called, once everything is released.
         *
         * @param problem why it did not open, or empty
         */
        void onEnd(String problem);
    }

    /** Gives the source a way to send notifications that come later. */
    interface SourceFactory {
        /**
         * Creates the source of one session.
         *
         * @param later takes each notification that is added or changed after the list was read, on any thread
         */
        BrowseSource create(java.util.function.Consumer<Notification> later);
    }

    /** Something the thread of the session does next. */
    private interface Job {
        void run() throws IOException, InterruptedException;
    }

    /** Requests that may wait for their answer. The next ones get {@code BUSY}. */
    private static final int MAX_REQUESTS = 16;
    /** Notifications and refused requests too. More means that nobody reads any more. */
    private static final int MAX_JOBS = 500;
    /** Bytes that may wait in the socket before the next message has to wait. */
    private static final int MAX_QUEUED = 32 * 1024;

    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    /** Null for a server that does not encrypt. */
    private final FrameCipher cipher;
    private final BlockingQueue<Job> jobs = new LinkedBlockingQueue<>();
    private final AtomicInteger waitingRequests = new AtomicInteger();
    /** The empty job wakes the thread, so that it sees the end. */
    private final BlockingSocket socket = new BlockingSocket(this::onMessage, () -> jobs.add(() -> { }));
    private final BrowseSource source;
    /** What is allowed at this moment. */
    private volatile BrowseAccess access;
    /** Id of the latest folder request. Older ones are given up, because the admin has moved on. */
    private volatile int newestFolder;
    /** What the browser was told last. Thread of the session only. */
    private BrowseAccess sentAccess;

    /**
     * @param access    what is allowed at the start; {@link #setAccess} changes it
     * @param cipher    encrypts this session, or null for a server that cannot; then only files may be allowed
     * @param connector opens the socket and gives it the listener
     */
    BrowseSession(SourceFactory sources, BrowseAccess access, FrameCipher cipher, Function<ServerSocket.Listener, ServerSocket> connector,
              Listener listener) {
        this.access = access;
        this.cipher = cipher;
        this.connector = connector;
        this.listener = listener;
        source = sources.create(notification -> add(() -> {
            if (this.access.getNotifications() == BrowseAccess.State.STATE_READY) {
                send(BrowseMessage.newBuilder().setNotification(notification));
            }
        }));
    }

    /** Starts the thread of the session. Call once. */
    void start() {
        new Thread(this::run, "browse").start();
    }

    /** Returns at once. The thread of the session sees it within a moment and releases everything. */
    void close() {
        socket.end();
    }

    /** Takes the current rights and tells the browser if they changed. Later requests are checked against them. */
    void setAccess(BrowseAccess next) {
        if (next.equals(access)) return;
        access = next;
        add(this::sendAccess);
    }

    /** The life of the session: open the socket, send the access, do jobs until the socket is over, release. */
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

    /** Queues a job from any thread. Ends the session if too many wait. */
    private void add(Job job) {
        if (jobs.size() >= MAX_JOBS) socket.end();
        else jobs.add(job);
    }

    /** Takes a request from the socket, on its thread. A message that cannot be read ends the session. */
    private void onMessage(ByteString bytes) {
        BrowseRequest request;
        try {
            BrowseMessage message = BrowseMessage.parseFrom(cipher == null ? bytes.toByteArray() : cipher.open(bytes));
            if (!message.hasRequest()) return;
            request = message.getRequest();
        } catch (InvalidProtocolBufferException | GeneralSecurityException e) {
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

    /**
     * Reads and sends the answer. A request that was given up still gets a last, empty response, because each request
     * must have one.
     */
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
                answer.send(BrowseResponse.newBuilder().setFolder(FolderListing.getDefaultInstance()), true);
            }
        } catch (BrowseException e) {
            refuse(request, Protocol.errorOf(e.code, e.getMessage()));
        } catch (RuntimeException e) {
            // Without its text, which may hold what was read.
            AppLog.w("browse", request.getQueryCase() + " failed: " + e.getClass().getSimpleName());
            refuse(request, Protocol.errorOf(ErrorCode.ERROR_CODE_INTERNAL, "The phone could not read this."));
        }
    }

    /** Null if the request is allowed. */
    private Error refusal(BrowseRequest request) {
        switch (request.getQueryCase()) {
            case LIST_FOLDER:
                return refusal(access.getFiles(), "Files");
            case LIST_CONVERSATIONS:
            case SYNC_MESSAGES:
                return refusal(access.getMessages(), "Messages");
            case SYNC_CALLS:
                return refusal(access.getCalls(), "Calls");
            case LIST_NOTIFICATIONS:
                return refusal(access.getNotifications(), "Notifications");
            case LIST_CONTACTS:
                return refusal(access.getContacts(), "Contacts");
            default:
                return Protocol.errorOf(ErrorCode.ERROR_CODE_UNSUPPORTED,
                        "This version of the phone app does not know that request.");
        }
    }

    /**
     * Says why a kind of data cannot be read.
     *
     * @param what name of its switch in the settings of the app
     * @return {@code null} if it is allowed
     */
    static Error refusal(BrowseAccess.State state, String what) {
        if (state == BrowseAccess.State.STATE_READY) return null;
        return Protocol.errorOf(ErrorCode.ERROR_CODE_ANDROID_PERMISSION, state == BrowseAccess.State.STATE_NO_PERMISSION
                ? "Android does not allow this yet. Open the settings of the app on the phone: \"" + what + "\" says what is missing."
                : "This is off on the phone. Turn on \"" + what + "\" in the settings of the app.");
    }

    /** Sends an error as the last response to a request. */
    private void refuse(BrowseRequest request, Error error) throws IOException, InterruptedException {
        send(BrowseMessage.newBuilder().setResponse(BrowseResponse.newBuilder().setId(request.getId()).setIsLast(true).setError(error)));
    }

    /** Tells the browser what is allowed, if it does not know yet. */
    private void sendAccess() throws IOException, InterruptedException {
        BrowseAccess now = access;
        if (now.equals(sentAccess)) return;
        sentAccess = now;
        send(BrowseMessage.newBuilder().setAccess(now));
    }

    /** Waits while the network is busy. */
    private void send(BrowseMessage.Builder message) throws IOException, InterruptedException {
        byte[] bytes = message.build().toByteArray();
        socket.send(cipher == null ? ByteString.of(bytes) : cipher.seal(bytes), MAX_QUEUED);
    }

    /** Sends the responses to one request with its id. */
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
        public void send(BrowseResponse.Builder part, boolean isLast) throws IOException, InterruptedException {
            finished = isLast;
            BrowseSession.this.send(BrowseMessage.newBuilder()
                    .setResponse(part.setId(request.getId()).setIsLast(isLast)));
        }
    }
}
