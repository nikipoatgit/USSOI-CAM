package com.github.nikipo.ussoi.tunnel;

import java.io.IOException;

/** One connection to a serial device, used once. {@code open}, {@code read} and {@code write} block. */
interface SerialLink {

    void open() throws LinkException;

    /** Waits for data. @return the number of bytes, or -1 at the end of the stream */
    int read(byte[] buffer) throws IOException;

    /** Returns when the bytes were handed to the device. */
    void write(byte[] bytes) throws IOException;

    /** May be called from any thread, also twice, and makes the blocking calls fail. */
    void close();
}
