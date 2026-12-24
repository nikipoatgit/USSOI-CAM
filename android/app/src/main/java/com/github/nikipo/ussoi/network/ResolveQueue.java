package com.github.nikipo.ussoi.network;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Asks for the address of one service at a time, because Android before 14 refuses a second question while one is
 * open. Pure logic for one thread; {@link Worker} does the asking.
 *
 * @param <T> what the worker needs to ask for a service
 */
final class ResolveQueue<T> {

    /** Does the asking and the waiting. */
    interface Worker<T> {
        /** Answer with {@link #succeeded} or {@link #failed}. */
        void resolve(String key, T service);

        /** Runs the task after the delay, on the thread of the queue. */
        void later(long delayMs, Runnable task);
    }

    /** Time before the same question is asked again. */
    static final long RETRY_MS = 500;
    /** How often one service is asked for before the next one gets its turn. */
    private static final int TRIES = 3;

    private final Worker<T> worker;
    private final Map<String, T> waiting = new LinkedHashMap<>();
    /** Key of the service that is being asked for. {@code null} while none is. */
    private String current;
    private T service;
    /** Whether the answer for {@link #current} is still of use. */
    private boolean wanted;
    private int failures;
    private boolean closed;

    ResolveQueue(Worker<T> worker) {
        this.worker = worker;
    }

    /** Queues a service, and asks at once if none is open. The same key replaces one that still waits. */
    void add(String key, T found) {
        waiting.put(key, found);
        next();
    }

    /** The service is gone. An open question for it goes on, but its answer is not used. */
    void remove(String key) {
        waiting.remove(key);
        if (key.equals(current)) wanted = false;
    }

    /** Drops everything that waits. An open question may still be answered, but no new one is asked. */
    void close() {
        closed = true;
        waiting.clear();
        wanted = false;
    }

    /** The open question was answered, so the next one follows. Returns whether the answer is still of use. */
    boolean succeeded() {
        boolean useful = wanted;
        current = null;
        next();
        return useful;
    }

    /**
     * The open question failed. It is asked again a little later, or given up after {@link #TRIES} failures.
     *
     * @param busy Android still works on an earlier question, so this one was not even asked
     */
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
