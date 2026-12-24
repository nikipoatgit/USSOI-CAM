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

/**
 * The live session of each phone that somebody has connected to since the server started. There is one object for the
 * whole server. All methods may be called from any thread.
 */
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

    /**
     * Gives the session of a phone and creates it if needed. A new one gets an event loop, which it keeps.
     *
     * @param device the stored phone. Its saved hello and state are used only for a new session
     */
    public DeviceSession session(DeviceStore.Device device) {
        return sessions.computeIfAbsent(device.deviceId(),
                id -> new DeviceSession(device, loops.next(), store, tunnels, ice, events, telemetry));
    }

    /** Gives the session only if there is one already. */
    public Optional<DeviceSession> find(String deviceId) {
        return Optional.ofNullable(sessions.get(deviceId));
    }

    /** False also for a phone without a session. */
    public boolean online(String deviceId) {
        DeviceSession session = sessions.get(deviceId);
        return session != null && session.online();
    }

    /** Sends all browsers the new names to choose from. Call it after {@link IceServers#setAdded}. */
    public void turnServersChanged() {
        for (DeviceSession session : sessions.values()) session.turnServersChanged();
    }

    /**
     * Ends everything that is open for a phone: control sockets, tunnels, shell, browsing and downloads. Call it after
     * the phone is deleted from the database, so that nothing can connect again.
     */
    public void remove(String deviceId) {
        DeviceSession session = sessions.remove(deviceId);
        if (session != null) session.remove();
        tunnels.removeDevice(deviceId);
        shells.removeDevice(deviceId);
        browses.removeDevice(deviceId);
        downloads.removeDevice(deviceId);
    }
}
