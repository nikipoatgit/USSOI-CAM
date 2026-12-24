package com.github.nikipo.ussoi.control;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

/**
 * The one thread that owns all session state. {@link Session} creates it and ends it with {@link #quit()}.
 * Never block it with file, camera, serial or network work.
 */
final class ControlThread implements Scheduler {

    private final HandlerThread thread = new HandlerThread("control");
    private final Handler handler;

    ControlThread() {
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** For Android classes that call back on a looper. */
    Looper looper() {
        return thread.getLooper();
    }

    @Override
    public void post(Runnable work) {
        handler.post(work);
    }

    @Override
    public Task after(long delayMs, Runnable work) {
        // A fresh object, so that cancelling one task cannot remove another with the same work.
        Runnable once = () -> work.run();
        handler.postDelayed(once, delayMs);
        return () -> handler.removeCallbacks(once);
    }

    /** Drops all waiting work and ends the thread. The work that runs at this moment still finishes. */
    void quit() {
        handler.removeCallbacksAndMessages(null);
        thread.quitSafely();
    }
}
