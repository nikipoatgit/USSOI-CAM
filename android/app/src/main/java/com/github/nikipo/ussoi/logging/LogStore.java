package com.github.nikipo.ussoi.logging;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * A folder of log files. Names sort by age, oldest first.
 * {@link RotatingLog} is the only user. The log writer thread calls it, so it may block.
 */
interface LogStore {
    /** Only log files, sorted. Other files in the folder are left out. */
    List<String> names() throws IOException;

    /** In bytes. */
    long size(String name) throws IOException;

    /** Creates the file if needed and appends to it. */
    OutputStream append(String name) throws IOException;

    void delete(String name) throws IOException;
}
