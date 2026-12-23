package com.github.nikipo.ussoi.media.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Holds remote candidates until the remote description is set, because WebRTC rejects earlier ones. */
final class PendingIce<T> {
    private final Consumer<T> sink;
    private List<T> waiting = new ArrayList<>();

    PendingIce(Consumer<T> sink) {
        this.sink = sink;
    }

    void add(T candidate) {
        if (waiting != null) waiting.add(candidate);
        else sink.accept(candidate);
    }

    void release() {
        if (waiting == null) return;
        List<T> ready = waiting;
        waiting = null;
        for (T candidate : ready) sink.accept(candidate);
    }
}
