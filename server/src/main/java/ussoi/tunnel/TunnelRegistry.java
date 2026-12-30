package ussoi.tunnel;

import io.netty.channel.EventLoopGroup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.TunnelRow;
import ussoi.v1.TunnelSignal;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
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
    private final UdpConnector udp;
    private volatile Consumer<String> onDeviceRemoved = deviceId -> { };

    /** @param udp stays open: the owner closes it after the sockets */
    public TunnelRegistry(EventLoopGroup loops, DeviceStore store, UdpConnector udp) {
        this.loops = loops;
        this.store = store;
        this.udp = udp;
    }

    /** True if the serial data of a phone can come over UDP. */
    public boolean supportsUdp() {
        return udp.available();
    }

    /**
     * Opens a new UDP path for a tunnel. Does nothing if the tunnel is not valid.
     *
     * @param request the signal with which the phone asked
     * @param iceServers for this side, see {@link UdpConnector#open}
     * @param reply sends the offer, without ICE servers, and candidates to the phone. Called on any thread
     */
    public void openUdp(String deviceId, TunnelSignal request, List<String> iceServers, Consumer<TunnelSignal> reply) {
        ensure(deviceId, request.getTunnelId()).whenComplete((row, e) -> {
            if (e != null) log.warn("{}: cannot open a UDP path: {}", deviceId, e.getMessage());
            else row.ifPresent(found -> tunnel(found).withLink(request.getLinkId(),
                    link -> link.openUdp(request, udp, iceServers, reply)));
        });
    }

    /** Passes an answer, a candidate or the end of a link to its tunnel. Ignored if there is no such link. */
    public void signal(String deviceId, TunnelSignal signal) {
        Tunnel tunnel = live.get(new Key(deviceId, signal.getTunnelId()));
        if (tunnel == null) return;
        tunnel.ifLink(signal.getLinkId(), link -> {
            if (signal.hasLinkClosed()) link.end("closed by the phone");
            else link.udpSignal(signal);
        });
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

    /** Sets who else must know that a phone was removed. It gets the id of the phone, on any thread. */
    void onDeviceRemoved(Consumer<String> listener) {
        onDeviceRemoved = listener;
    }

    /** Ends and forgets the tunnels of a phone that was removed. */
    public void removeDevice(String deviceId) {
        onDeviceRemoved.accept(deviceId);
        live.forEach((key, tunnel) -> {
            if (key.deviceId.equals(deviceId) && live.remove(key, tunnel)) tunnel.deviceRemoved();
        });
    }
}
