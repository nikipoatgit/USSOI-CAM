package com.github.nikipo.ussoi.logging;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Appends lines to the newest file and keeps at most {@code maxFiles} of {@code maxBytes}. Not thread safe.
 * It opens a file with the first line. After {@link #close} the next line opens it again.
 */
final class RotatingLog {

    private final LogStore store;
    private final int maxFiles;
    private final long maxBytes;
    private OutputStream out;
    /** Bytes in the open file. */
    private long written;

    RotatingLog(LogStore store, int maxFiles, long maxBytes) {
        this.store = store;
        this.maxFiles = maxFiles;
        this.maxBytes = maxBytes;
    }

    /** Whether a file is one of ours, so that nothing else in the folder is counted or deleted. */
    static boolean isLogName(String name) {
        return name != null && name.startsWith("ussoi-") && name.endsWith(".log");
    }

    /**
     * Appends a line and its line break. Starts a new file first if this one would grow over the limit.
     *
     * @param nowMs time of day, which names a new file
     */
    void write(String line, long nowMs) throws IOException {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        if (out == null) openNewest(nowMs);
        if (written > 0 && written + bytes.length > maxBytes) {
            close();
            openNew(nowMs);
        }
        out.write(bytes);
        written += bytes.length;
    }

    void flush() throws IOException {
        if (out != null) out.flush();
    }

    /** Closes the file. Never fails. */
    void close() {
        if (out == null) return;
        try {
            out.close();
        } catch (IOException ignored) {
            // The folder may be gone; there is nothing left to save.
        }
        out = null;
    }

    /** Goes on in the newest file if it has room, so that a restart of the app does not make a new one. */
    private void openNewest(long nowMs) throws IOException {
        List<String> names = store.names();
        String newest = names.isEmpty() ? null : names.get(names.size() - 1);
        long size = newest == null ? maxBytes : store.size(newest);
        if (size < maxBytes) {
            written = size;
            out = store.append(newest);
        } else {
            openNew(nowMs);
        }
    }

    /** Deletes the oldest files to make room, then creates one. */
    private void openNew(long nowMs) throws IOException {
        List<String> names = store.names();
        for (int i = 0; i <= names.size() - maxFiles; i++) store.delete(names.get(i));
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date(nowMs));
        out = store.append("ussoi-" + stamp + ".log");
        written = 0;
    }
}
