package com.github.nikipo.ussoi.shell;

import java.io.IOException;

/**
 * A running shell and its terminal. {@link ShellSession} uses it from several threads: one reads, one writes and one
 * waits for the end. {@link ShellProcess} is the real one; tests use a fake.
 */
interface Terminal {

    /** Starts the shell for one {@link ShellSession}. */
    interface Launcher {
        /**
         * @throws IOException if it cannot start, with a text for the admin
         */
        Terminal start() throws IOException;
    }

    /**
     * Waits a moment for output.
     *
     * @return the number of bytes, 0 if there is none yet, -1 once nobody can write any more
     */
    int read(byte[] buffer) throws IOException;

    /** Writes all bytes as input. Waits while the program does not read. */
    void write(byte[] bytes) throws IOException;

    /** Sets the size in characters. Has no effect after {@link #close}. */
    void resize(int columns, int rows);

    /**
     * Waits until the shell has ended, then ends what it left behind. Call once.
     *
     * @return the exit code of the shell
     */
    int waitFor();

    /** Ends the shell and everything it started. */
    void kill();

    /** Releases the terminal. Call after the last read. */
    void close();
}
