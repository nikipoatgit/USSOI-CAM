package com.github.nikipo.ussoi.control;

/** The control thread, seen as a place to run things. */
public interface Scheduler {

    interface Task {
        void cancel();
    }

    void post(Runnable work);

    Task after(long delayMs, Runnable work);
}
