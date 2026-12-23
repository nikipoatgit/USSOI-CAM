package ussoi.tunnel;

import io.netty.channel.EventLoopGroup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.TunnelRow;
import ussoi.ws.CloseCode;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** All tunnels. */
public final class Tunnels {
    private record Key(String deviceId, String tunnelId) {}

    private static final Pattern TUNNEL_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Logger log = LoggerFactory.getLogger(Tunnels.class);

    private final Map<Key, Tunnel> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final DeviceStore store;

    public Tunnels(EventLoopGroup loops, DeviceStore store) {
        this.loops = loops;
        this.store = store;
    }

    public Tunnel tunnel(TunnelRow row) {
        return live.computeIfAbsent(new Key(row.deviceId(), row.tunnelId()),
                key -> new Tunnel(key.deviceId + "/" + key.tunnelId, loops.next()));
    }

    public Tunnel.Usage usage(TunnelRow row) {
        Tunnel tunnel = live.get(new Key(row.deviceId(), row.tunnelId()));
        return tunnel == null ? new Tunnel.Usage(false, 0, 0) : tunnel.usage();
    }

    /** Empty if the id is not valid or the device is gone. */
    public CompletableFuture<Optional<TunnelRow>> ensure(String deviceId, String tunnelId) {
        if (!TUNNEL_ID.matcher(tunnelId).matches()) return CompletableFuture.completedFuture(Optional.empty());
        return store.ensureTunnel(deviceId, tunnelId);
    }

    /** The phone announced a tunnel or gave it a new name. */
    public void register(String deviceId, String tunnelId, String name) {
        ensure(deviceId, tunnelId).thenCompose(row -> {
            if (row.isEmpty()) {
                log.warn("{}: tunnel \"{}\" refused, its id is not valid or there are too many",
                        deviceId, Text.clean(tunnelId, 64));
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

    private void drop(Key key) {
        Tunnel tunnel = live.remove(key);
        if (tunnel != null) tunnel.closeAll(CloseCode.UNKNOWN_TARGET, "this device was removed");
    }

    public void removeDevice(String deviceId) {
        for (Key key : live.keySet()) {
            if (key.deviceId.equals(deviceId)) drop(key);
        }
    }
}
