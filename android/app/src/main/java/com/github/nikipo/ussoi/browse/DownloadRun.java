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

/** One download over one socket, on a thread of its own. The file is read only as fast as the network takes it. */
final class DownloadRun {

    /** Called on the thread of the download. */
    interface Listener {
        void onOpen();

        /** Always, once everything is released. @param problem why it is not complete, or null */
        void onEnd(Error problem);
    }

    private static final int FRAME = 64 * 1024;
    private static final int MAX_QUEUED = 192 * 1024;

    private final SharedFiles files;
    private final String path;
    private final Function<ServerSocket.Listener, ServerSocket> connector;
    private final Listener listener;
    private final OwnSocket socket = new OwnSocket(bytes -> { }, () -> { });
    private final Pace pace = new Pace(nowMs());

    DownloadRun(SharedFiles files, String path, Function<ServerSocket.Listener, ServerSocket> connector, Listener listener) {
        this.files = files;
        this.path = path;
        this.connector = connector;
        this.listener = listener;
    }

    void start() {
        new Thread(this::run, "download").start();
    }

    /** Returns at once. The thread sees it within a moment and releases everything. */
    void close() {
        socket.end();
    }

    void tick(boolean slowLink) {
        pace.tick(nowMs(), slowLink);
    }

    private void run() {
        Error problem = null;
        boolean complete = false;
        try (DownloadBody body = DownloadBody.of(files, path)) {
            socket.open(connector);
            socket.send(ByteString.of(body.head().toByteArray()), MAX_QUEUED);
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

    private static long nowMs() {
        return System.nanoTime() / 1_000_000;
    }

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

        void sendRest() throws IOException {
            if (used == 0) return;
            send(buffer, 0, used);
            used = 0;
        }

        private void send(byte[] bytes, int from, int count) throws IOException {
            try {
                socket.send(ByteString.of(bytes, from, count), MAX_QUEUED);
                long waitMs = pace.sent(nowMs(), count);
                if (waitMs > 0) Thread.sleep(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
        }
    }
}
