package com.github.nikipo.ussoi.network;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Asks for the address of one service at a time, because Android before 14 refuses a second question while one is
 * open. Pure logic for one thread; {@link Worker} does the asking.
 */
final class ResolveQueue<T> {

    interface Worker<T> {
        /** Answer with {@link #succeeded} or {@link #failed}. */
        void resolve(String key, T service);

        void later(long delayMs, Runnable task);
    }

    static final long RETRY_MS = 500;
    private static final int TRIES = 3;

    private final Worker<T> worker;
    private final Map<String, T> waiting = new LinkedHashMap<>();
    private String current;
    private T service;
    private boolean wanted;
    private int failures;
    private boolean closed;

    ResolveQueue(Worker<T> worker) {
        this.worker = worker;
    }

    void add(String key, T found) {
        waiting.put(key, found);
        next();
    }

    void remove(String key) {
        waiting.remove(key);
        if (key.equals(current)) wanted = false;
    }

    void close() {
        closed = true;
        waiting.clear();
        wanted = false;
    }

    /** Returns whether the answer is still of use. */
    boolean succeeded() {
        boolean useful = wanted;
        current = null;
        next();
        return useful;
    }

    /** @param busy Android still works on an earlier question, so this one was not even asked */
    void failed(boolean busy) {
        if (!busy) failures++;
        worker.later(RETRY_MS, this::again);
    }

    private void again() {
        if (wanted && failures < TRIES) {
            worker.resolve(current, service);
        } else {
            current = null;
            next();
        }
    }

    private void next() {
        if (closed || current != null || waiting.isEmpty()) return;
        Iterator<Map.Entry<String, T>> first = waiting.entrySet().iterator();
        Map.Entry<String, T> entry = first.next();
        current = entry.getKey();
        service = entry.getValue();
        first.remove();
        wanted = true;
        failures = 0;
        worker.resolve(current, service);
    }
}
