package com.github.nikipo.ussoi.logging;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/** A folder of log files. Names sort by age, oldest first. */
interface LogStore {
    List<String> names() throws IOException;

    long size(String name) throws IOException;

    /** Creates the file if needed and appends to it. */
    OutputStream append(String name) throws IOException;

    void delete(String name) throws IOException;
}
