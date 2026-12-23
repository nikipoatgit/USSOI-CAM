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
 */
final class ShellRun {

    /** Called on the threads of the shell. */
    interface Listener {
        void onOpen();

        /** Always, once everything is released. @param problem why it did not open or broke, or empty */
        void onEnd(String problem);
    }

    static final int BYTES_PER_S = 256 * 1024;
    static final int BYTES_PER_S_ON_SLOW_LINK = 8 * 1024;
    private static final int READ_BUFFER = 4096;
    private static final int MAX_QUEUED = 16 * 1024;
    private static final int MAX_INPUT = 256 * 1024;
    /** Shorter than the server waits for the answer. */
    private static final long SOCKET_OPEN_LIMIT_MS = 7_000;
    /** What the shell printed at its end is still sent, but something it left behind must not keep it open. */
    private static final long LAST_OUTPUT_LIMIT_MS = 5_000;
    private static final long THREAD_END_LIMIT_MS = 3_000;

    private final Terminal.Launcher launcher;
    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final ByteQueue input = new ByteQueue(MAX_INPUT);
    private final CountDownLatch socketDecided = new CountDownLatch(1);
    private volatile boolean socketOpen;
    private volatile boolean over;
    private volatile boolean exited;
    private volatile int exitCode;
    private volatile long exitedAt;
    private volatile int bytesPerS = BYTES_PER_S;
    private volatile Terminal terminal;

    ShellRun(Terminal.Launcher launcher, Function<ServerSocket.Listener, ServerSocket> connector, Listener listener) {
        this.launcher = launcher;
        this.connector = connector;
        this.listener = listener;
    }

    void start() {
        new Thread(this::run, "shell").start();
    }

    /** Returns at once. The thread of the shell sees it within a moment and releases everything. */
    void close() {
        over = true;
        socketDecided.countDown();
    }

    void setSlowLink(boolean slow) {
        bytesPerS = slow ? BYTES_PER_S_ON_SLOW_LINK : BYTES_PER_S;
    }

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

    private void sayGoodbye(ServerSocket socket, Thread waiter) throws InterruptedException {
        waiter.join(THREAD_END_LIMIT_MS);
        send(socket, ShellMessage.newBuilder().setExit(ShellExit.newBuilder().setCode(exitCode)));
    }

    private static void send(ServerSocket socket, ShellMessage.Builder message) {
        socket.send(ByteString.of(message.build().toByteArray()));
    }

    private void writeInput() {
        try {
            for (byte[] chunk = input.take(); chunk != null; chunk = input.take()) terminal.write(chunk);
        } catch (IOException e) {
            // The shell has ended; the reading thread tells.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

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
