package com.github.nikipo.ussoi.shell;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import com.github.nikipo.ussoi.logging.AppLog;
import com.termux.terminal.Pty;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Android's own shell, with the rights of this app.
 * The terminal comes from the native library of Termux through {@link Pty}, because an app cannot make one in Java.
 */
public final class ShellProcess implements Terminal {

    private static final String SHELL = "/system/bin/sh";
    /** How long a read waits for output. */
    private static final int WAIT_MS = 200;
    /** Time between SIGHUP and SIGKILL, for programs to end cleanly. */
    private static final int HANGUP_GRACE_MS = 200;
    /**
     * Name of a variable in the environment of everything a shell starts. Each shell has a value of its own, which
     * finds its processes again.
     */
    private static final String MARK = "USSOI_SHELL";

    /** Process of the shell, and also the id of its session. */
    private final int pid;
    /** The variable as {@code /proc} shows it: name, equals sign, value. */
    private final byte[] mark;
    private final ParcelFileDescriptor terminal;
    /** Guarded by this object, so that a late resize does not reach a closed terminal. */
    private boolean closed;

    private ShellProcess(int pid, String mark, ParcelFileDescriptor terminal) {
        this.pid = pid;
        this.mark = (MARK + "=" + mark).getBytes(StandardCharsets.US_ASCII);
        this.terminal = terminal;
    }

    /**
     * Starts a shell in the private folder of the app, with 80 columns and 24 rows.
     *
     * @throws IOException if Android or the native library does not allow it
     */
    static ShellProcess start(Context context) throws IOException {
        int[] pid = new int[1];
        String home = context.getFilesDir().getPath();
        String mark = UUID.randomUUID().toString();
        try {
            int descriptor = Pty.start(SHELL, home, new String[]{"sh"}, environment(context, home, mark), pid, 24, 80);
            return new ShellProcess(pid[0], mark, ParcelFileDescriptor.adoptFd(descriptor));
        } catch (RuntimeException | LinkageError e) {
            // The second one if the library does not work on this phone.
            AppLog.e("shell", "The shell cannot be started", e);
            throw new IOException("Android did not let the app start a shell.");
        }
    }

    /** The environment of the app with the values a terminal needs, as {@code NAME=value}. */
    private static String[] environment(Context context, String home, String mark) {
        // Android's own tools, such as "am", need what the app got from the system.
        Map<String, String> values = new HashMap<>(System.getenv());
        values.put(MARK, mark);
        values.put("HOME", home);
        values.put("TMPDIR", context.getCacheDir().getPath());
        values.put("TERM", "xterm-256color");
        values.put("LANG", "en_US.UTF-8");
        String[] lines = new String[values.size()];
        int i = 0;
        for (Map.Entry<String, String> value : values.entrySet()) lines[i++] = value.getKey() + "=" + value.getValue();
        return lines;
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        try {
            if (!ready(OsConstants.POLLIN)) return 0;
            int count = Os.read(terminal.getFileDescriptor(), buffer, 0, buffer.length);
            return count == 0 ? -1 : count;
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.EINTR) return 0;
            if (e.errno == OsConstants.EIO) return -1; // how Linux says that the other side is closed
            throw new IOException(e);
        }
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        try {
            for (int done = 0; done < bytes.length; ) {
                done += Os.write(terminal.getFileDescriptor(), bytes, done, bytes.length - done);
            }
        } catch (ErrnoException e) {
            throw new IOException(e);
        }
    }

    /**
     * Waits up to {@link #WAIT_MS} for the terminal.
     *
     * @param event a {@code POLL} constant
     */
    private boolean ready(int event) throws ErrnoException {
        StructPollfd poll = new StructPollfd();
        poll.fd = terminal.getFileDescriptor();
        poll.events = (short) event;
        return Os.poll(new StructPollfd[]{poll}, WAIT_MS) > 0;
    }

    @Override
    public synchronized void resize(int columns, int rows) {
        if (!closed) Pty.resize(terminal.getFd(), rows, columns);
    }

    @Override
    public int waitFor() {
        int code = Pty.waitFor(pid);
        kill();
        return code;
    }

    @Override
    public void kill() {
        if (signalAll(OsConstants.SIGHUP) == 0) return;
        SystemClock.sleep(HANGUP_GRACE_MS);
        signalAll(OsConstants.SIGKILL);
    }

    /**
     * Sends a signal to everything the shell started.
     * Finds also what runs in the background, by the session of the shell or, if it left that, by the mark.
     *
     * @return how many processes were found
     */
    private int signalAll(int signal) {
        String[] names = new File("/proc").list((dir, name) -> Character.isDigit(name.charAt(0)));
        int found = 0;
        if (names == null) return 0;
        for (String name : names) {
            if (sessionOf(name) != pid && !isMarked(name)) continue;
            found++;
            try {
                Os.kill(Integer.parseInt(name), signal);
            } catch (ErrnoException e) {
                // It has just ended.
            }
        }
        return found;
    }

    /** True if the process has the mark of this shell in its environment. */
    private boolean isMarked(String process) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        try (InputStream file = new FileInputStream("/proc/" + process + "/environ")) {
            byte[] buffer = new byte[4096];
            for (int count = file.read(buffer); count > 0; count = file.read(buffer)) all.write(buffer, 0, count);
        } catch (IOException e) {
            return false; // it has ended, or is not ours
        }
        return contains(all.toByteArray(), mark);
    }

    /** True if {@code part} is somewhere in {@code all}. */
    static boolean contains(byte[] all, byte[] part) {
        for (int at = 0; at + part.length <= all.length; at++) {
            int same = 0;
            while (same < part.length && all[at + same] == part[same]) same++;
            if (same == part.length) return true;
        }
        return false;
    }

    /** The session id of a process, or -1. */
    private static int sessionOf(String process) {
        try (BufferedReader file = new BufferedReader(new FileReader("/proc/" + process + "/stat"))) {
            return sessionIn(file.readLine());
        } catch (IOException e) {
            return -1; // it has ended, or is not ours
        }
    }

    /**
     * Takes the session id from a line of {@code /proc/<pid>/stat}.
     * The line is "pid (name) state parent group session ..."; the name may hold spaces and brackets.
     *
     * @return -1 if there is none
     */
    static int sessionIn(String stat) {
        if (stat == null) return -1;
        String[] fields = stat.substring(stat.lastIndexOf(')') + 1).trim().split(" ");
        return fields.length > 3 ? Integer.parseInt(fields[3]) : -1;
    }

    @Override
    public synchronized void close() {
        closed = true;
        try {
            terminal.close();
        } catch (IOException e) {
            AppLog.w("shell", "The terminal was not closed: " + e.getMessage());
        }
    }
}
