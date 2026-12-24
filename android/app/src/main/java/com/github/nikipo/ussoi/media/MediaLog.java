package com.github.nikipo.ussoi.media;

import android.util.Log;

/**
 * Where media code logs. The app core may redirect it; the default is logcat.
 * Code calls the static methods, from any thread. Never log credentials or SDP.
 */
public interface MediaLog {

    /**
     * Writes one entry. Called on any thread.
     * @param priority one of the {@link Log} priorities
     * @param component the part that logs, such as {@code stream}
     * @param requestId the request the entry belongs to; may be empty, never {@code null}
     * @param cause may be {@code null}
     */
    void log(int priority, String component, String requestId, String message, Throwable cause);

    /** Sends all later entries to another sink. The app does this once, when it starts. */
    static void setSink(MediaLog sink) {
        Holder.sink = sink;
    }

    /** Logs normal progress. */
    static void i(String component, String requestId, String message) {
        Holder.sink.log(Log.INFO, component, requestId, message, null);
    }

    /**
     * Logs a problem that the code can handle.
     * @param cause may be {@code null}
     */
    static void w(String component, String requestId, String message, Throwable cause) {
        Holder.sink.log(Log.WARN, component, requestId, message, cause);
    }

    /**
     * Logs a failure.
     * @param cause may be {@code null}
     */
    static void e(String component, String requestId, String message, Throwable cause) {
        Holder.sink.log(Log.ERROR, component, requestId, message, cause);
    }

    /** Keeps the sink private, because every field of an interface is public and final. */
    final class Holder {
        private static volatile MediaLog sink = (priority, component, requestId, message, cause) -> {
            String line = requestId.isEmpty() ? message : message + " rid=" + requestId;
            if (cause != null) line += '\n' + Log.getStackTraceString(cause);
            Log.println(priority, "ussoi." + component, line);
        };

        private Holder() {
        }
    }
}
