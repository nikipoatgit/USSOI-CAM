package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.network.CloseCodes;
import com.github.nikipo.ussoi.network.ServerConnection;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.TunnelPath;

/**
 * One try to join a serial device to the server, with its own reader and writer thread.
 * Losing either side ends the attempt. Bytes are never dropped quietly: if one side is too slow, the attempt
 * ends with an error.
 *
 * <p>{@link Tunnel} makes one for each try and uses it once: {@link #start}, then {@link #close}, also after the
 * attempt ended by itself, because only {@code close} lets go of the device.
 */
final class TunnelAttempt {

    /**
     * Hears how the attempt goes. Called on the threads of the attempt or of its socket, never on the control thread.
     */
    interface Listener {
        /** The device and the server connection are both open, and bytes flow. */
        void onOpen();

        /** The way the bytes take now. May come before {@link #onOpen}. */
        default void onPath(TunnelPath path) {
        }

        /**
         * The attempt failed or lost one side. At most once, and not after {@link #close}.
         *
         * @param retry false if another try cannot help
         */
        void onEnd(Error error, boolean retry);
    }

    /** Most bytes that may wait in each direction. About 20 s of a 115200 baud line. */
    static final int MAX_WAITING_BYTES = 256 * 1024;
    private static final int READ_BUFFER = 4096;
    /** How long to wait for the previous attempt to let go of the device. After that this one tries anyway. */
    private static final long PREVIOUS_RELEASE_LIMIT_MS = 8_000;
    private static final long SOCKET_OPEN_LIMIT_MS = 15_000;
    /** How long {@link #release} waits for each of the two threads. */
    private static final long THREAD_END_LIMIT_MS = 3_000;

    private final SerialLink link;
    /** Opens the connection to the server for this tunnel. May return null if it reports the end at once. */
    private final Function<SwitchedConnection.Listener, ServerConnection> connector;
    private final Listener listener;
    private final ByteQueue toDevice = new ByteQueue(MAX_WAITING_BYTES);
    /** True once the attempt ended or was closed. From then on nothing is reported. */
    private final AtomicBoolean over = new AtomicBoolean();
    private final CountDownLatch socketOpen = new CountDownLatch(1);
    /** Opens when the device is free again. */
    private final CountDownLatch released = new CountDownLatch(1);
    private final Thread reader;
    private final Thread writer;
    private volatile ServerConnection socket;

    /**
     * Prepares the attempt. Nothing happens before {@link #start}.
     *
     * @param id        the id of the tunnel, used in the names of the threads
     * @param link      a new link that this attempt owns and closes
     * @param connector opens the socket to the server; called on the reader thread
     * @param previous  the attempt that may still hold the device, or null
     */
    TunnelAttempt(String id, SerialLink link, Function<SwitchedConnection.Listener, ServerConnection> connector,
                  TunnelAttempt previous, Listener listener) {
        this.link = link;
        this.connector = connector;
        this.listener = listener;
        // Not the attempt itself: Android keeps what a finished thread ran, so each retry would keep all earlier ones.
        CountDownLatch before = previous == null ? null : previous.released;
        reader = new Thread(() -> openAndRead(before), id + "-read");
        writer = new Thread(this::writeToDevice, id + "-write");
    }

    /** Opens the device and then the server connection in the background. The listener hears the result. */
    void start() {
        reader.start();
    }

    /** Returns at once; the threads and the device are released in the background. */
    void close() {
        over.set(true);
        new Thread(this::release, "tunnel-close").start();
    }

    /**
     * The phone changed its network. Returns at once.
     *
     * @return false if this attempt cannot go on and must be replaced
     */
    boolean networkChanged() {
        ServerConnection open = socket;
        return open != null && open.networkChanged();
    }

    /** The control connection is up again. */
    void serverReachable() {
        ServerConnection open = socket;
        if (open != null) open.serverReachable();
    }

    /**
     * Waits until {@link #close} has finished its work. Blocks, so never call it on the control thread.
     *
     * @return false if the device was not released in time
     */
    boolean awaitRelease(long timeoutMs) throws InterruptedException {
        return released.await(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** Closes both sides, waits for the threads and then tells {@link #awaitRelease}. Runs on its own thread. */
    private void release() {
        toDevice.close();
        link.close();
        ServerConnection open = socket;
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

    /**
     * The reader thread: opens the device, then the server connection, and reads until one of them ends.
     *
     * @param before opens when the previous attempt has let go of the device; may be null
     */
    private void openAndRead(CountDownLatch before) {
        try {
            if (before != null) before.await(PREVIOUS_RELEASE_LIMIT_MS, TimeUnit.MILLISECONDS);
            if (over.get()) return;
            link.open();
            if (over.get()) return;
            socket = connector.apply(new FromServer());
            if (over.get()) {
                if (socket != null) socket.abort();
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

    /** Sends what the device says to the server, until the attempt is over or the network is too slow. */
    private void readFromDevice() throws IOException {
        byte[] buffer = new byte[READ_BUFFER];
        while (!over.get()) {
            int count = link.read(buffer);
            if (count < 0) throw new IOException("end of stream");
            if (count == 0) continue;
            if (socket.queuedBytes() + count > MAX_WAITING_BYTES
                    || !socket.send(ByteString.of(buffer, 0, count))) {
                end(ErrorCode.ERROR_CODE_INTERNAL,
                        "The network is too slow for the serial data, so the tunnel was closed and some data was lost.",
                        true);
                return;
            }
        }
    }

    /** The writer thread: hands the bytes of the server to the device, until the queue is closed. */
    private void writeToDevice() {
        try {
            for (byte[] chunk = toDevice.take(); chunk != null; chunk = toDevice.take()) link.write(chunk);
        } catch (IOException | RuntimeException e) {
            end(ErrorCode.ERROR_CODE_NOT_FOUND, "Writing to the serial device failed; some data was lost.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reports the end once. Later reasons, and any after {@link #close}, are ignored. */
    private void end(ErrorCode code, String message, boolean retry) {
        if (over.compareAndSet(false, true)) {
            listener.onEnd(Error.newBuilder().setCode(code).setMessage(message).build(), retry);
        }
    }

    /** The server side. Its calls come from the thread of the socket. */
    private final class FromServer implements SwitchedConnection.Listener {
        @Override
        public void onPath(TunnelPath path) {
            if (!over.get()) listener.onPath(path);
        }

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
            } else if (code == CloseCodes.NO_UDP_PATH) {
                end(ErrorCode.ERROR_CODE_NO_UDP_PATH, reason, true);
            } else if (code == CloseCodes.REFUSED) {
                end(ErrorCode.ERROR_CODE_UNSUPPORTED, reason, false);
            } else {
                end(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, "The tunnel lost its connection to the server.", true);
            }
        }
    }
}
