package com.github.nikipo.ussoi.logging;

import android.content.Context;
import android.util.Log;

import androidx.documentfile.provider.DocumentFile;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Logs to logcat and to a rotating file. Any thread may log; one thread writes.
 * Never pass passwords, tokens, keys, TURN credentials or SDP to it, nor paths or personal data of the phone.
 * Logging never blocks: if the queue is full, the line goes only to logcat and the file says how many are missing.
 * The component is a short name such as {@code "service"}; the request id is the one of the browser's request.
 */
public final class AppLog {

    /** In each folder. */
    private static final int MAX_FILES = 5;
    /** Of one file. */
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    /** One entry that waits to be written. */
    private static final class Line {
        final long atMs = System.currentTimeMillis();
        final char level;
        final String component;
        final String requestId;
        final String text;

        Line(char level, String component, String requestId, String text) {
            this.level = level;
            this.component = component;
            this.requestId = requestId;
            this.text = text;
        }
    }

    private static final BlockingQueue<Line> QUEUE = new ArrayBlockingQueue<>(4000);
    /** Lines that did not fit in the queue since the last one was written. */
    private static final AtomicInteger LOST = new AtomicInteger();
    private static volatile boolean folderChanged;

    private AppLog() {
    }

    /**
     * Starts the writer. Call once for the process. Lines from before wait in the queue.
     *
     * @param folder gives the chosen log folder, or {@code null} if there is none; asked on the writer thread
     */
    public static void start(Context context, Supplier<DocumentFile> folder) {
        Context app = context.getApplicationContext();
        Thread writer = new Thread(() -> writeForever(app, folder), "log-writer");
        writer.setDaemon(true);
        writer.setPriority(Thread.MIN_PRIORITY);
        writer.start();
    }

    /** The user chose another folder: use it from the next line on. */
    public static void onFolderChanged() {
        folderChanged = true;
    }

    public static void i(String component, String text) {
        add('I', component, null, text);
    }

    public static void i(String component, String requestId, String text) {
        add('I', component, requestId, text);
    }

    public static void w(String component, String text) {
        add('W', component, null, text);
    }

    public static void w(String component, String requestId, String text) {
        add('W', component, requestId, text);
    }

    public static void e(String component, String text, Throwable error) {
        e(component, null, text, error);
    }

    /**
     * @param requestId may be {@code null} or empty
     * @param error     its stack trace is added; may be {@code null}
     */
    public static void e(String component, String requestId, String text, Throwable error) {
        add('E', component, requestId, error == null ? text : text + "\n" + Log.getStackTraceString(error));
    }

    private static void add(char level, String component, String requestId, String text) {
        String shown = requestId == null || requestId.isEmpty() ? text : text + " rid=" + requestId;
        int priority = level == 'I' ? Log.INFO : level == 'W' ? Log.WARN : Log.ERROR;
        Log.println(priority, "ussoi." + component, shown);
        if (!QUEUE.offer(new Line(level, component, requestId, text))) LOST.incrementAndGet();
    }

    /**
     * The loop of the writer. If the chosen folder fails, it goes on in the app's own storage until a folder is chosen.
     */
    private static void writeForever(Context app, Supplier<DocumentFile> folder) {
        SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US);
        RotatingLog fallback = new RotatingLog(new FileLogStore(new File(app.getFilesDir(), "log")), MAX_FILES, MAX_BYTES);
        RotatingLog chosen = openChosen(app, folder);
        try {
            while (true) {
                Line line = QUEUE.take();
                if (folderChanged) {
                    folderChanged = false;
                    if (chosen != null) chosen.close();
                    chosen = openChosen(app, folder);
                }
                String text = format(time, line);
                int lost = LOST.getAndSet(0);
                if (lost > 0) text += "\n(" + lost + " lines lost, the log queue was full)";
                if (chosen != null && !write(chosen, text, line.atMs)) {
                    chosen.close();
                    chosen = null;
                    text = "The chosen log folder cannot be written; logging to app storage\n" + text;
                }
                if (chosen == null) write(fallback, text, line.atMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The log in the chosen folder, or {@code null} if there is none or it cannot be read. */
    private static RotatingLog openChosen(Context app, Supplier<DocumentFile> folder) {
        DocumentFile dir;
        try {
            dir = folder.get();
        } catch (RuntimeException e) {
            Log.w("ussoi.log", "Cannot read which log folder was chosen; logging to app storage", e);
            return null;
        }
        return dir == null ? null : new RotatingLog(new SafLogStore(app, dir), MAX_FILES, MAX_BYTES);
    }

    /**
     * Writes one entry, and flushes when no other waits.
     *
     * @return false if the folder cannot be written; the log is then closed
     */
    private static boolean write(RotatingLog log, String text, long atMs) {
        try {
            log.write(text, atMs);
            if (QUEUE.isEmpty()) log.flush();
            return true;
        } catch (IOException | RuntimeException e) {
            // Document providers also throw unchecked exceptions when a folder disappears.
            Log.w("ussoi.log", "Cannot write the log file", e);
            log.close();
            return false;
        }
    }

    private static String format(SimpleDateFormat time, Line line) {
        String rid = line.requestId == null || line.requestId.isEmpty() ? "-" : line.requestId;
        return time.format(new Date(line.atMs)) + " " + line.level + " " + line.component + " rid=" + rid + " " + line.text;
    }
}
