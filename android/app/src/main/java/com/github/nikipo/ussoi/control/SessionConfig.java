package com.github.nikipo.ussoi.control;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;

import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;

import java.util.List;

/**
 * The settings one session runs with. Changes in the UI apply to the next session. The service makes one from
 * {@link Settings} for each {@link Session}. It never changes afterwards.
 */
public final class SessionConfig {

    /** What the user still has to fill in before a session can start. */
    public enum Missing {
        SERVER("Choose a ground station or enter its address."),
        VALID_SERVER("This is not a valid address."),
        ROOM("Enter the room."),
        PASSWORD("Enter the room password.");

        /** What to do, in words for the user. */
        public final String message;

        Missing(String message) {
            this.message = message;
        }
    }

    final ServerAddress server;
    final String room;
    final String password;
    /** The name that people see. The phone's model if the user gave none. */
    final String phoneName;
    /** The random id by which the server knows this phone. A new install gets a new one. */
    final String deviceId;
    /**
     * Usually stays the same when the app is installed again. Only a hint for admins, and {@code null} if Android has
     * none.
     */
    final String androidId;
    final List<TunnelConfig> tunnels;

    @SuppressLint("HardwareIds") // the server is the user's own, and shows that the app was installed again
    private SessionConfig(Context context, Settings settings, ServerAddress server) {
        this.server = server;
        this.room = settings.room().trim();
        this.password = settings.password();
        String name = settings.phoneName().trim();
        this.phoneName = name.isEmpty() ? Build.MODEL : name;
        this.deviceId = settings.deviceId();
        this.androidId = android.provider.Settings.Secure.getString(
                context.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
        this.tunnels = settings.tunnels();
    }

    /** Returns {@code null} if everything needed is filled in, otherwise the first thing that is missing. */
    public static Missing missing(Settings settings) {
        if (settings.server().trim().isEmpty()) return Missing.SERVER;
        if (ServerAddress.parse(settings.server()) == null) return Missing.VALID_SERVER;
        if (settings.room().trim().isEmpty()) return Missing.ROOM;
        if (settings.password().isEmpty()) return Missing.PASSWORD;
        return null;
    }

    /** Reads the settings as they are at this moment. Call only if {@link #missing} found nothing. */
    public static SessionConfig from(Context context, Settings settings) {
        return new SessionConfig(context, settings, ServerAddress.parse(settings.server()));
    }
}
