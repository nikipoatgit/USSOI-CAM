package com.github.nikipo.ussoi.browse;

import com.google.protobuf.MessageLite;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import ussoi.v1.BrowseReply;

/** Sends a long list in replies that are small enough for one message each. */
final class Parts<T extends MessageLite> {

    static final int MAX_ENTRIES = 200;
    private static final int MAX_BYTES = 128 * 1024;

    private final BrowseSource.Sink sink;
    private final Function<List<T>, BrowseReply.Builder> wrap;
    private final List<T> waiting = new ArrayList<>();
    private int bytes;

    Parts(BrowseSource.Sink sink, Function<List<T>, BrowseReply.Builder> wrap) {
        this.sink = sink;
        this.wrap = wrap;
    }

    void add(T entry) throws IOException, InterruptedException {
        int size = entry.getSerializedSize();
        if (waiting.size() == MAX_ENTRIES || !waiting.isEmpty() && bytes + size > MAX_BYTES) send(false);
        waiting.add(entry);
        bytes += size;
    }

    void finish() throws IOException, InterruptedException {
        send(true);
    }

    private void send(boolean last) throws IOException, InterruptedException {
        sink.send(wrap.apply(waiting), last);
        waiting.clear();
        bytes = 0;
    }
}
