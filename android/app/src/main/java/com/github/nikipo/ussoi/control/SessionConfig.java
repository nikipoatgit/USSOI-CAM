package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;

import java.util.List;

/** The settings one session runs with. Changes in the UI apply to the next session. */
public final class SessionConfig {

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
        this.phoneName = settings.phoneName().trim();
        this.deviceId = settings.deviceId();
        this.tunnels = settings.tunnels();
    }

    /** Null if everything needed is filled in, otherwise what is missing. */
    public static String problem(Settings settings) {
        if (settings.server().trim().isEmpty()) return "Enter the server address.";
        if (ServerAddress.parse(settings.server()) == null) return "The server address is not valid.";
        if (settings.room().trim().isEmpty()) return "Enter the room.";
        if (settings.password().isEmpty()) return "Enter the room password.";
        if (settings.phoneName().trim().isEmpty()) return "Enter a name for this phone.";
        return null;
    }

    /** Call only if {@link #problem} found nothing. */
    public static SessionConfig from(Settings settings) {
        return new SessionConfig(settings, ServerAddress.parse(settings.server()));
    }
}
