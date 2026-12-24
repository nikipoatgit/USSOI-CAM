package com.github.nikipo.ussoi.control;

/** The control thread, seen as a place to run things. Tests put their own in its place. May be used from any thread. */
public interface Scheduler {

    /** Work that waits for its time. */
    interface Task {
        /** Drops the work if it has not started. Otherwise does nothing. */
        void cancel();
    }

    /** Runs the work as soon as the thread is free, after what already waits. */
    void post(Runnable work);

    /** Runs the work once after the delay, unless the returned task is cancelled. */
    Task after(long delayMs, Runnable work);
}
