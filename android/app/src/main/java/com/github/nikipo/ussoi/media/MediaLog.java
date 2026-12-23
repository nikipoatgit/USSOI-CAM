package com.github.nikipo.ussoi.media;

import android.util.Log;

/** Where media code logs. The app core may redirect it; the default is logcat. */
public interface MediaLog {

    /** @param priority one of the {@link Log} priorities; {@code requestId} may be empty */
    void log(int priority, String component, String requestId, String message, Throwable cause);

    static void setSink(MediaLog sink) {
        Holder.sink = sink;
    }

    static void i(String component, String requestId, String message) {
        Holder.sink.log(Log.INFO, component, requestId, message, null);
    }

    static void w(String component, String requestId, String message, Throwable cause) {
        Holder.sink.log(Log.WARN, component, requestId, message, cause);
    }

    static void e(String component, String requestId, String message, Throwable cause) {
        Holder.sink.log(Log.ERROR, component, requestId, message, cause);
    }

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
