package com.github.nikipo.ussoi.media.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Holds ICE candidates back until the description they belong to is in place: remote ones until the offer is applied,
 * because WebRTC rejects earlier ones, and local ones until the answer is sent.
 * Not thread-safe: {@link PeerSession} uses it on the media thread.
 * @param <T> the kind of candidate
 */
final class PendingIceCandidates<T> {
    private final Consumer<T> sink;
    /** Candidates in the order they came, or {@code null} once they pass straight through. */
    private List<T> waiting = new ArrayList<>();

    PendingIceCandidates(Consumer<T> sink) {
        this.sink = sink;
    }

    /** Passes a candidate on, or keeps it until {@link #release}. */
    void add(T candidate) {
        if (waiting != null) waiting.add(candidate);
        else sink.accept(candidate);
    }

    /** Passes on all waiting candidates in order. Later ones go through at once. More calls do nothing. */
    void release() {
        if (waiting == null) return;
        List<T> ready = waiting;
        waiting = null;
        for (T candidate : ready) sink.accept(candidate);
    }
}
