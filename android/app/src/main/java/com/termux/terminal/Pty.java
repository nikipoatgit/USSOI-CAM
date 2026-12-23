package com.termux.terminal;

/**
 * Opens Termux's native calls for a pseudo terminal to this app. They are only visible inside this package, and an
 * app cannot make a terminal in Java. Nothing else of the library is used.
 */
public final class Pty {

    private Pty() {
    }

    /** @return the file descriptor of the terminal; the process id is put into {@code pid} */
    public static int start(String program, String folder, String[] arguments, String[] environment, int[] pid,
                            int rows, int columns) {
        return JNI.createSubprocess(program, folder, arguments, environment, pid, rows, columns);
    }

    public static void resize(int descriptor, int rows, int columns) {
        JNI.setPtyWindowSize(descriptor, rows, columns);
    }

    /** Waits for the end. Gives the exit code, or the negative signal that ended it. */
    public static int waitFor(int pid) {
        return JNI.waitFor(pid);
    }
}
