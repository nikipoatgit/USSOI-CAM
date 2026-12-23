package com.github.nikipo.ussoi.shell;

import java.io.IOException;

/** A running shell and its terminal. */
interface Terminal {

    interface Launcher {
        Terminal start() throws IOException;
    }

    /** Waits a moment for output. 0 if there is none yet, -1 once nobody can write any more. */
    int read(byte[] buffer) throws IOException;

    /** Waits while the program does not read. */
    void write(byte[] bytes) throws IOException;

    void resize(int columns, int rows);

    /** Waits until the shell has ended, then ends what it left behind. Call once. */
    int waitFor();

    /** Ends the shell and everything it started. */
    void kill();

    /** Call after the last read. */
    void close();
}
