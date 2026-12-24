package com.github.nikipo.ussoi.storage;

import android.content.SharedPreferences;

/**
 * A stored yes or no that is off by default and asked often, so it is decrypted only once. Safe on any thread.
 * There must be only one for each key, and nothing else may write the key. It never reads as on while off is stored.
 */
final class CachedBooleanPreference {

    private final SharedPreferences prefs;
    private final String key;
    /** Null until it was read. Written only with the lock, so that a slow first read cannot undo a change. */
    private volatile Boolean on;

    CachedBooleanPreference(SharedPreferences prefs, String key) {
        this.prefs = prefs;
        this.key = key;
    }

    /** Fast after the first call. */
    boolean isOn() {
        Boolean known = on;
        return known != null ? known : read();
    }

    private synchronized boolean read() {
        if (on == null) on = prefs.getBoolean(key, false);
        return on;
    }

    /** Changes the value for all threads and stores it. */
    synchronized void set(boolean value) {
        // Off counts before it is stored, on only afterwards.
        if (!value) on = false;
        prefs.edit().putBoolean(key, value).apply();
        on = value;
    }
}
