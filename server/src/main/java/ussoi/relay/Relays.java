package ussoi.relay;

import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.UserStore.Session;
import ussoi.relay.Relay.Owner;
import ussoi.ws.CloseCode;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** The open relays of one kind, at most one for each phone. */
public final class Relays<T extends Relay> {
    @FunctionalInterface
    public interface Factory<T> {
        T create(Owner owner, EventExecutor loop, Runnable onEnd);
    }

    private final Map<String, T> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final String replaced;
    private final Factory<T> factory;

    /** @param replaced what an admin reads when somebody opens a new one on the same phone */
    public Relays(EventLoopGroup loops, String replaced, Factory<T> factory) {
        this.loops = loops;
        this.replaced = replaced;
        this.factory = factory;
    }

    /**
     * One that is open on this phone ends, so that a forgotten one never stands in the way. Call it on the event
     * loop of the phone right before the phone is asked, so that both see several openings in the same order.
     */
    public void open(String id, String deviceId, Session login) {
        end(deviceId, CloseCode.REPLACED, replaced);
        live.put(id, factory.create(new Owner(id, deviceId, login.userId(), login.tokenHash()), loops.next(),
                () -> live.remove(id)));
    }

    public void cancel(String id) {
        end(id, "The phone did not open it.");
    }

    public void end(String id, String reason) {
        T relay = live.get(id);
        if (relay != null) relay.end(CloseCode.NORMAL, reason);
    }

    public Optional<T> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(live.get(id)).filter(relay -> relay.owner.deviceId().equals(deviceId));
    }

    public Optional<T> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(live.get(id)).filter(relay -> relay.owner.loginHash().equals(loginHash));
    }

    public void removeDevice(String deviceId) {
        end(deviceId, CloseCode.UNKNOWN_TARGET, "This phone was removed.");
    }

    private void end(String deviceId, int code, String reason) {
        for (T relay : live.values()) if (relay.owner.deviceId().equals(deviceId)) relay.end(code, reason);
    }
}
