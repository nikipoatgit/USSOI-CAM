package com.github.nikipo.ussoi.control;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import ussoi.v1.Envelope;

/**
 * What the browser has to get again, or at all, once the control connection is back. A network change makes new ICE
 * candidates and breaks that connection at the same moment, and a send into a dead socket reports no error.
 * So candidates are repeated, which browsers ignore. An answer must arrive once, so it is kept only while offline.
 * Part of {@link Outbox}, on the control thread.
 */
final class SignalReplayBuffer {

    /** Most signals kept. The oldest one makes room for a new one. */
    static final int MAX = 64;

    private final Deque<Envelope.Builder> kept = new ArrayDeque<>();

    /**
     * Keeps the signal if a later connection needs it.
     *
     * @param online whether the signal is also sent now
     */
    void add(Envelope.Builder signal, boolean online) {
        if (online && !signal.getSignal().hasIceCandidate()) return;
        if (kept.size() == MAX) kept.poll();
        kept.add(signal);
    }

    /** Returns what to send over a new connection, oldest first. Candidates stay kept for the connection after it. */
    List<Envelope.Builder> takeForNewConnection() {
        List<Envelope.Builder> signals = new ArrayList<>(kept);
        kept.removeIf(signal -> !signal.getSignal().hasIceCandidate());
        return signals;
    }

    /** The peer connection they belong to is gone. */
    void clear() {
        kept.clear();
    }
}
