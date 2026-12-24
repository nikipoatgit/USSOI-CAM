package ussoi.device;

import io.netty.channel.EventLoopGroup;
import ussoi.browse.Browse;
import ussoi.browse.Downloads;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.TelemetryLog;
import ussoi.relay.Relays;
import ussoi.shell.Shell;
import ussoi.tunnel.Tunnels;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** The live session of each device that somebody has connected to since the server started. */
public final class Devices {
    private final Map<String, DeviceSession> sessions = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final DeviceStore store;
    private final Tunnels tunnels;
    private final Relays<Shell> shells;
    private final Relays<Browse> browses;
    private final Downloads downloads;
    private final IceServers ice;
    private final EventLog events;
    private final TelemetryLog telemetry;

    public Devices(EventLoopGroup loops, DeviceStore store, Tunnels tunnels, Relays<Shell> shells, Relays<Browse> browses,
                   Downloads downloads, IceServers ice, EventLog events, TelemetryLog telemetry) {
        this.loops = loops;
        this.store = store;
        this.tunnels = tunnels;
        this.shells = shells;
        this.browses = browses;
        this.downloads = downloads;
        this.ice = ice;
        this.events = events;
        this.telemetry = telemetry;
    }

    public DeviceSession session(DeviceStore.Device device) {
        return sessions.computeIfAbsent(device.deviceId(),
                id -> new DeviceSession(device, loops.next(), store, tunnels, ice, events, telemetry));
    }

    public Optional<DeviceSession> find(String deviceId) {
        return Optional.ofNullable(sessions.get(deviceId));
    }

    public boolean online(String deviceId) {
        DeviceSession session = sessions.get(deviceId);
        return session != null && session.online();
    }

    /** Browsers get the new names to choose from. */
    public void turnServersChanged() {
        for (DeviceSession session : sessions.values()) session.turnServersChanged();
    }

    /** Call after the device is deleted from the database. */
    public void remove(String deviceId) {
        DeviceSession session = sessions.remove(deviceId);
        if (session != null) session.remove();
        tunnels.removeDevice(deviceId);
        shells.removeDevice(deviceId);
        browses.removeDevice(deviceId);
        downloads.removeDevice(deviceId);
    }
}
