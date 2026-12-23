package com.github.nikipo.ussoi.control;

import android.os.Build;

import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;

import java.util.List;

/** The settings one session runs with. Changes in the UI apply to the next session. */
public final class SessionConfig {

    public enum Missing {
        SERVER("Choose a ground station or enter its address."),
        VALID_SERVER("This is not a valid address."),
        ROOM("Enter the room."),
        PASSWORD("Enter the room password.");

        public final String message;

        Missing(String message) {
            this.message = message;
        }
    }

    final ServerAddress server;
    final String room;
    final String password;
    final String phoneName;
    final String deviceId;
    final List<TunnelConfig> tunnels;

    private SessionConfig(Settings settings, ServerAddress server) {
        this.server = server;
        this.room = settings.room().trim();
        this.password = settings.password();
        String name = settings.phoneName().trim();
        this.phoneName = name.isEmpty() ? Build.MODEL : name;
        this.deviceId = settings.deviceId();
        this.tunnels = settings.tunnels();
    }

    /** Null if everything needed is filled in, otherwise the first thing that is missing. */
    public static Missing missing(Settings settings) {
        if (settings.server().trim().isEmpty()) return Missing.SERVER;
        if (ServerAddress.parse(settings.server()) == null) return Missing.VALID_SERVER;
        if (settings.room().trim().isEmpty()) return Missing.ROOM;
        if (settings.password().isEmpty()) return Missing.PASSWORD;
        return null;
    }

    /** Call only if {@link #missing} found nothing. */
    public static SessionConfig from(Settings settings) {
        return new SessionConfig(settings, ServerAddress.parse(settings.server()));
    }
}
