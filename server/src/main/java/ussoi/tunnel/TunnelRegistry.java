package ussoi.tunnel;

import io.netty.channel.EventLoopGroup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.TunnelRow;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * All tunnels of all phones: the live ones in memory, their ids and names in the database. There is one object for the
 * whole server. Methods may be called from any thread.
 */
public final class TunnelRegistry {
    private record Key(String deviceId, String tunnelId) {}

    /** What a phone may use as the id of a tunnel. */
    private static final Pattern TUNNEL_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger(TunnelRegistry.class);

    /** The tunnels that somebody has connected to since the server started. */
    private final Map<Key, Tunnel> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final DeviceStore store;

    public TunnelRegistry(EventLoopGroup loops, DeviceStore store) {
        this.loops = loops;
        this.store = store;
    }

    /** Gives the live tunnel and creates it if needed. A new one gets an event loop, which it keeps. */
    public Tunnel tunnel(TunnelRow row) {
        return live.computeIfAbsent(new Key(row.deviceId(), row.tunnelId()),
                key -> new Tunnel(key.deviceId + "/" + key.tunnelId, loops.next()));
    }

    /** Who is connected to a tunnel. It does not create one. */
    public Tunnel.Usage usage(TunnelRow row) {
        Tunnel tunnel = live.get(new Key(row.deviceId(), row.tunnelId()));
        return tunnel == null ? new Tunnel.Usage(false, 0, 0) : tunnel.usage();
    }

    /**
     * Finds a tunnel in the database and adds it if it is missing.
     *
     * @return empty if the id is not valid, the phone was removed, or it has too many tunnels already
     */
    public CompletableFuture<Optional<TunnelRow>> ensure(String deviceId, String tunnelId) {
        if (!TUNNEL_ID.matcher(tunnelId).matches()) return CompletableFuture.completedFuture(Optional.empty());
        return store.ensureTunnel(deviceId, tunnelId);
    }

    /** Stores a tunnel that the phone announced or gave a new name. A problem is only logged. */
    public void register(String deviceId, String tunnelId, String name) {
        ensure(deviceId, tunnelId).thenCompose(row -> {
            if (row.isEmpty()) {
                log.warn("{}: tunnel \"{}\" refused, its id is not valid or there are too many",
                        deviceId, TextUtils.clean(tunnelId, 64));
                return CompletableFuture.completedFuture(null);
            }
            return store.renameTunnel(deviceId, tunnelId, name);
        }).whenComplete((ok, e) -> {
            if (e != null) log.warn("{}: cannot store a tunnel: {}", deviceId, e.getMessage());
        });
    }

    /** Ends the serial tools of a user whose tokens are no longer valid. */
    public void closeUser(String userId) {
        for (Tunnel tunnel : live.values()) tunnel.closeUser(userId);
    }

    /** Ends and forgets the tunnels of a phone that was removed. */
    public void removeDevice(String deviceId) {
        live.forEach((key, tunnel) -> {
            if (key.deviceId.equals(deviceId) && live.remove(key, tunnel)) tunnel.deviceRemoved();
        });
    }
}
