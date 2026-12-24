package com.github.nikipo.ussoi.shell;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;
import com.github.nikipo.ussoi.tunnel.ByteQueue;

import com.google.protobuf.InvalidProtocolBufferException;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.ShellExit;
import ussoi.v1.ShellMessage;

/**
 * One shell joined to one socket, used once. It ends when either side ends. Output waits in the shell while the network
 * is busy, so nothing is lost and little is queued in front of commands and telemetry.
 * {@link ShellManager} creates it and calls {@link #start} once. It has three threads: {@code shell} for output and
 * lifetime, {@code shell-write} for input, and {@code shell-wait} for the end of the shell.
 */
final class ShellSession {

    /** Called on the threads of the shell. */
    interface Listener {
        /** The shell runs and its socket is open. */
        void onOpen();

        /**
         * Always called, once everything is released.
         *
         * @param problem why it did not open or broke, or empty
         */
        void onEnd(String problem);
    }

    /** Most output that is sent. */
    static final int BYTES_PER_S = 256 * 1024;
    /** Most output that is sent while something more urgent waits for the network. */
    static final int BYTES_PER_S_ON_SLOW_LINK = 8 * 1024;
    private static final int READ_BUFFER = 4096;
    /** Bytes that may wait in the socket before the terminal is read again. */
    private static final int MAX_QUEUED = 16 * 1024;
    /** Bytes of input that may wait for the shell. More ends it. */
    private static final int MAX_INPUT = 256 * 1024;
    /** How long the socket may take to open. Shorter than the server waits for the answer. */
    private static final long SOCKET_OPEN_LIMIT_MS = 7_000;
    /** What the shell printed at its end is still sent, but something it left behind must not keep it open. */
    private static final long LAST_OUTPUT_LIMIT_MS = 5_000;
    /** How long to wait for each of the other two threads at the end. */
    private static final long THREAD_END_LIMIT_MS = 3_000;

    private final Terminal.Launcher launcher;
    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final ByteQueue input = new ByteQueue(MAX_INPUT);
    /** Released once the socket is open or this run is over. */
    private final CountDownLatch socketDecided = new CountDownLatch(1);
    private volatile boolean socketOpen;
    /** Somebody wants the end. */
    private volatile boolean over;
    /** The shell has ended. {@link #exitCode} and {@link #exitedAt} are set before. */
    private volatile boolean exited;
    private volatile int exitCode;
    /** From {@link System#nanoTime}. */
    private volatile long exitedAt;
    private volatile int bytesPerS = BYTES_PER_S;
    private volatile Terminal terminal;

    /**
     * @param connector opens the socket and gives it the listener
     */
    ShellSession(Terminal.Launcher launcher, Function<ServerSocket.Listener, ServerSocket> connector,
            Listener listener) {
        this.launcher = launcher;
        this.connector = connector;
        this.listener = listener;
    }

    /** Starts the shell and its threads. Call once. */
    void start() {
        new Thread(this::run, "shell").start();
    }

    /** Returns at once. The thread of the shell sees it within a moment and releases everything. */
    void close() {
        over = true;
        socketDecided.countDown();
    }

    /** Changes the speed of the output, from any thread. */
    void setSlowLink(boolean slow) {
        bytesPerS = slow ? BYTES_PER_S_ON_SLOW_LINK : BYTES_PER_S;
    }

    /** The life of the shell: start it, open the socket, send output until either side ends, release. */
    private void run() {
        String problem = "";
        ServerSocket socket = null;
        Thread waiter = new Thread(() -> {
            exitCode = terminal.waitFor();
            exitedAt = System.nanoTime();
            exited = true;
        }, "shell-wait");
        Thread writer = new Thread(this::writeInput, "shell-write");
        try {
            terminal = launcher.start();
            waiter.start();
            socket = connector.apply(new FromServer());
            socketDecided.await(SOCKET_OPEN_LIMIT_MS, TimeUnit.MILLISECONDS);
            if (socketOpen && !over) {
                writer.start();
                listener.onOpen();
                sendOutput(socket);
                if (!over) sayGoodbye(socket, waiter);
            } else {
                problem = "The phone could not open the connection for the shell.";
            }
        } catch (IOException e) {
            problem = e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            AppLog.e("shell", "The shell failed", e);
            problem = "The phone app had an internal error. Its log has the details.";
        } finally {
            over = true;
            input.close();
            if (socket != null) socket.close();
            release(waiter, writer);
            listener.onEnd(problem);
        }
    }

    /** Ends what still runs and waits for the other threads before the terminal is closed. */
    private void release(Thread waiter, Thread writer) {
        if (terminal == null) return;
        if (!exited) terminal.kill();
        try {
            waiter.join(THREAD_END_LIMIT_MS);
            writer.join(THREAD_END_LIMIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        terminal.close();
    }

    /** Sends output until the shell has ended and nothing is left, or the run is over. */
    private void sendOutput(ServerSocket socket) throws IOException, InterruptedException {
        byte[] buffer = new byte[READ_BUFFER];
        while (!over) {
            int count = terminal.read(buffer);
            if (count < 0 || count == 0 && exited) return;
            if (exited && System.nanoTime() - exitedAt > TimeUnit.MILLISECONDS.toNanos(LAST_OUTPUT_LIMIT_MS)) return;
            if (count == 0) continue;
            while (!over && socket.queuedBytes() > MAX_QUEUED) Thread.sleep(20);
            send(socket, ShellMessage.newBuilder().setData(com.google.protobuf.ByteString.copyFrom(buffer, 0, count)));
            Thread.sleep(count * 1000L / bytesPerS);
        }
    }

    /** Sends the exit code, so that the browser knows that the shell ended by itself. */
    private void sayGoodbye(ServerSocket socket, Thread waiter) throws InterruptedException {
        waiter.join(THREAD_END_LIMIT_MS);
        send(socket, ShellMessage.newBuilder().setExit(ShellExit.newBuilder().setCode(exitCode)));
    }

    private static void send(ServerSocket socket, ShellMessage.Builder message) {
        socket.send(ByteString.of(message.build().toByteArray()));
    }

    /** Passes input to the shell, on a thread of its own, because a write waits while the program does not read. */
    private void writeInput() {
        try {
            for (byte[] chunk = input.take(); chunk != null; chunk = input.take()) terminal.write(chunk);
        } catch (IOException e) {
            // The shell has ended; the reading thread tells.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Takes input and sizes from the browser, on the thread of the socket. */
    private final class FromServer implements ServerSocket.Listener {
        @Override
        public void onOpen() {
            socketOpen = true;
            socketDecided.countDown();
        }

        @Override
        public void onMessage(ByteString bytes) {
            ShellMessage message;
            try {
                message = ShellMessage.parseFrom(bytes.toByteArray());
            } catch (InvalidProtocolBufferException e) {
                close();
                return;
            }
            if (message.hasSize()) {
                terminal.resize(message.getSize().getColumns(), message.getSize().getRows());
            } else if (message.hasData() && !input.offer(message.getData().toByteArray())) {
                AppLog.w("shell", "Too much input that nobody reads, so the shell ends");
                close();
            }
        }

        @Override
        public void onEnd(int code, String reason) {
            socketOpen = false;
            close();
        }
    }
}
