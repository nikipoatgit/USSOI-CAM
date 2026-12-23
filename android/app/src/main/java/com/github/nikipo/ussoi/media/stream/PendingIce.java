package com.github.nikipo.ussoi.media.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Holds ICE candidates back until the description they belong to is in place: remote ones until the offer is
 * applied, because WebRTC rejects earlier ones, and local ones until the answer is sent.
 */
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
