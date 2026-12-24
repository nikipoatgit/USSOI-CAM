package com.github.nikipo.ussoi.browse;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerSocket;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.function.Function;

import okio.ByteString;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * One download over one socket, on a thread of its own, used once. The file is read only as fast as the network takes
 * it. It sends a {@code DownloadHeader}, then the raw bytes, then an empty frame that means complete. A failed download
 * loses its socket without that frame.
 */
final class DownloadSession {

    /** Called on the thread of the download. */
    interface Listener {
        /** The header is sent and the content follows. */
        void onOpen();

        /**
         * Always called, once everything is released.
         *
         * @param problem why it is not complete, or {@code null}
         */
        void onEnd(Error problem);
    }

    /** Largest message with content, in bytes. */
    private static final int FRAME = 64 * 1024;
    /** Bytes that may wait in the socket before the next frame has to wait. */
    private static final int MAX_QUEUED = 192 * 1024;

    private final SharedFiles files;
    private final String path;
    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final BlockingSocket socket = new BlockingSocket(bytes -> { }, () -> { });
    private final DownloadThrottle throttle = new DownloadThrottle(nowMs());

    /**
     * @param path      as the browser sent it; checked by {@link SharedFiles#resolve}
     * @param connector opens the socket and gives it the listener
     */
    DownloadSession(SharedFiles files, String path, Function<ServerSocket.Listener, ServerSocket> connector, Listener listener) {
        this.files = files;
        this.path = path;
        this.connector = connector;
        this.listener = listener;
    }

    /** Starts the thread of the download. Call once. */
    void start() {
        new Thread(this::run, "download").start();
    }

    /** Returns at once. The thread sees it within a moment and releases everything. */
    void close() {
        socket.end();
    }

    /** Adapts the speed. Called about twice a second, from the control thread. */
    void tick(boolean slowLink) {
        throttle.tick(nowMs(), slowLink);
    }

    private void run() {
        Error problem = null;
        boolean complete = false;
        try (DownloadBody body = DownloadBody.of(files, path)) {
            socket.open(connector);
            socket.send(ByteString.of(body.header().toByteArray()), MAX_QUEUED);
            listener.onOpen();
            Frames frames = new Frames();
            body.write(frames);
            frames.sendRest();
            // Only now does the server know that nothing is missing.
            socket.send(ByteString.EMPTY, MAX_QUEUED);
            socket.drain();
            complete = true;
        } catch (BrowseException e) {
            problem = Protocol.errorOf(e.code, e.getMessage());
        } catch (IOException e) {
            problem = Protocol.errorOf(ErrorCode.ERROR_CODE_INTERNAL, "The phone could not send this.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            AppLog.w("browse", "A download failed: " + e.getClass().getSimpleName());
            problem = Protocol.errorOf(ErrorCode.ERROR_CODE_INTERNAL, "The phone could not send this.");
        } finally {
            socket.release(complete);
            listener.onEnd(problem);
        }
    }

    /** A clock that only moves forward. Its zero has no meaning. */
    private static long nowMs() {
        return System.nanoTime() / 1_000_000;
    }

    /** Cuts what is written into frames, and waits for the socket and the {@link DownloadThrottle} after each. */
    private final class Frames extends OutputStream {
        private final byte[] buffer = new byte[FRAME];
        private int used;

        @Override
        public void write(int value) throws IOException {
            buffer[used++] = (byte) value;
            if (used == FRAME) sendRest();
        }

        @Override
        public void write(byte[] bytes, int from, int count) throws IOException {
            while (count > 0) {
                if (used == 0 && count >= FRAME) {
                    // Most of a large file. The socket makes its own copy.
                    send(bytes, from, FRAME);
                    from += FRAME;
                    count -= FRAME;
                    continue;
                }
                int part = Math.min(count, FRAME - used);
                System.arraycopy(bytes, from, buffer, used, part);
                used += part;
                from += part;
                count -= part;
                if (used == FRAME) sendRest();
            }
        }

        /** Sends what is in the buffer, also if it is less than a frame. */
        void sendRest() throws IOException {
            if (used == 0) return;
            send(buffer, 0, used);
            used = 0;
        }

        private void send(byte[] bytes, int from, int count) throws IOException {
            try {
                socket.send(ByteString.of(bytes, from, count), MAX_QUEUED);
                long waitMs = throttle.sent(nowMs(), count);
                if (waitMs > 0) Thread.sleep(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }
}
