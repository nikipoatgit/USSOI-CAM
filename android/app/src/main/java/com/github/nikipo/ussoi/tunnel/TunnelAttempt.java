package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.network.CloseCodes;
import com.github.nikipo.ussoi.network.ServerSocket;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * One try to join a serial device to the server, with its own reader and writer thread.
 * Losing either side ends the attempt. Bytes are never dropped quietly: if one side is too slow, the attempt
 * ends with an error.
 */
final class TunnelAttempt {

    interface Listener {
        void onOpen();

        /** At most once, and not after {@link #close}. */
        void onEnd(Error error, boolean retry);
    }

    /** About 20 s of a 115200 baud line. */
    static final int MAX_WAITING_BYTES = 256 * 1024;
    private static final int READ_BUFFER = 4096;
    private static final long PREVIOUS_RELEASE_LIMIT_MS = 8_000;
    private static final long SOCKET_OPEN_LIMIT_MS = 15_000;
    private static final long THREAD_END_LIMIT_MS = 3_000;

    private final SerialLink link;
    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final ByteQueue toDevice = new ByteQueue(MAX_WAITING_BYTES);
    private final AtomicBoolean over = new AtomicBoolean();
    private final CountDownLatch socketOpen = new CountDownLatch(1);
    private final CountDownLatch released = new CountDownLatch(1);
    private final Thread reader;
    private final Thread writer;
    private volatile ServerSocket socket;

    /** @param previous the attempt that may still hold the device, or null */
    TunnelAttempt(String id, SerialLink link, Function<ServerSocket.Listener, ServerSocket> connector,
                  TunnelAttempt previous, Listener listener) {
        this.link = link;
        this.connector = connector;
        this.listener = listener;
        // Not the attempt itself: Android keeps what a finished thread ran, so each retry would keep all earlier ones.
        CountDownLatch before = previous == null ? null : previous.released;
        reader = new Thread(() -> openAndRead(before), id + "-read");
        writer = new Thread(this::writeToDevice, id + "-write");
    }

    void start() {
        reader.start();
    }

    /** Returns at once; the threads and the device are released in the background. */
    void close() {
        over.set(true);
        new Thread(this::release, "tunnel-close").start();
    }

    boolean awaitRelease(long timeoutMs) throws InterruptedException {
        return released.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void release() {
        toDevice.close();
        link.close();
        ServerSocket open = socket;
        if (open != null) open.close();
        reader.interrupt();
        try {
            reader.join(THREAD_END_LIMIT_MS);
            writer.join(THREAD_END_LIMIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (socket != null) socket.abort();
        released.countDown();
    }

    /** @param before opens when the previous attempt has let go of the device; may be null */
    private void openAndRead(CountDownLatch before) {
        try {
            if (before != null) before.await(PREVIOUS_RELEASE_LIMIT_MS, TimeUnit.MILLISECONDS);
            if (over.get()) return;
            link.open();
            if (over.get()) return;
            socket = connector.apply(new FromServer());
            if (over.get()) {
                socket.abort();
                return;
            }
            if (!socketOpen.await(SOCKET_OPEN_LIMIT_MS, TimeUnit.MILLISECONDS)) {
                end(ErrorCode.ERROR_CODE_TIMEOUT, "The server did not open the tunnel connection.", true);
                return;
            }
            writer.start();
            listener.onOpen();
            readFromDevice();
        } catch (LinkException e) {
            end(e.code, e.getMessage(), e.code != ErrorCode.ERROR_CODE_UNSUPPORTED);
        } catch (IOException e) {
            end(ErrorCode.ERROR_CODE_NOT_FOUND, "The connection to the serial device was lost.", true);
        } catch (InterruptedException e) {
            // close() was called.
        } catch (RuntimeException e) {
            end(ErrorCode.ERROR_CODE_INTERNAL, "The serial device failed: " + e, true);
        }
    }

    private void readFromDevice() throws IOException {
        byte[] buffer = new byte[READ_BUFFER];
        while (!over.get()) {
            int count = link.read(buffer);
            if (count < 0) throw new IOException("end of stream");
            if (count == 0) continue;
            if (socket.queuedBytes() + count > MAX_WAITING_BYTES
                    || !socket.send(ByteString.of(Arrays.copyOf(buffer, count)))) {
                end(ErrorCode.ERROR_CODE_INTERNAL,
                        "The network is too slow for the serial data, so the tunnel was closed and some data was lost.",
                        true);
                return;
            }
        }
    }

    private void writeToDevice() {
        try {
            for (byte[] chunk = toDevice.take(); chunk != null; chunk = toDevice.take()) link.write(chunk);
        } catch (IOException | RuntimeException e) {
            end(ErrorCode.ERROR_CODE_NOT_FOUND, "Writing to the serial device failed; some data was lost.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void end(ErrorCode code, String message, boolean retry) {
        if (over.compareAndSet(false, true)) {
            listener.onEnd(Error.newBuilder().setCode(code).setMessage(message).build(), retry);
        }
    }

    private final class FromServer implements ServerSocket.Listener {
        @Override
        public void onOpen() {
            socketOpen.countDown();
        }

        @Override
        public void onMessage(ByteString bytes) {
            if (!toDevice.offer(bytes.toByteArray())) {
                end(ErrorCode.ERROR_CODE_INTERNAL,
                        "The serial device is too slow for the data, so the tunnel was closed and some data was lost.",
                        true);
            }
        }

        @Override
        public void onEnd(int code, String reason) {
            if (code == CloseCodes.REPLACED) {
                end(ErrorCode.ERROR_CODE_INVALID_STATE, "Another connection took over this tunnel.", false);
            } else {
                end(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, "The tunnel lost its connection to the server.", true);
            }
        }
    }
}
