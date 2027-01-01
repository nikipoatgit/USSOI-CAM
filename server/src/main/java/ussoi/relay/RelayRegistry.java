package ussoi.relay;

import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.UserStore.Session;
import ussoi.relay.Relay.Owner;
import ussoi.ws.CloseCode;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The open relays of one kind, at most one for each phone. The server has one object for shells and one for browsing.
 * Methods may be called from any thread, but see {@link #open}.
 *
 * @param <T> the kind of relay
 */
public final class RelayRegistry<T extends Relay> {
    /** Creates a relay of this kind. */
    @FunctionalInterface
    public interface Factory<T> {
        /**
         * Creates the relay for one opening.
         *
         * @param loop the event loop it must use
         * @param onEnd the relay must run it when it ends
         */
        T create(Owner owner, EventExecutor loop, Runnable onEnd);
    }

    /** The open relays by id. */
    private final Map<String, T> live = new ConcurrentHashMap<>();
    private final EventLoopGroup loops;
    private final String replaced;
    private final Factory<T> factory;

    /**
     * Creates the list for one kind of relay.
     *
     * @param replaced what an admin reads when somebody opens a new one on the same phone
     */
    public RelayRegistry(EventLoopGroup loops, String replaced, Factory<T> factory) {
        this.loops = loops;
        this.replaced = replaced;
        this.factory = factory;
    }

    /**
     * Creates a relay for a phone. One that is open on this phone ends, so that a forgotten one never stands in the
     * way. Call it on the event loop of the phone right before the phone is asked, so that both see several openings in
     * the same order.
     *
     * @param id new random id, which both sides name when they open their socket
     * @param login the login of the admin, the only one that may use it
     */
    public void open(String id, String deviceId, Session login) {
        end(deviceId, CloseCode.REPLACED, replaced);
        live.put(id, factory.create(new Owner(id, deviceId, login.userId(), login.tokenHash()), loops.next(),
                () -> live.remove(id)));
    }

    /** Whether this phone has one now. */
    public boolean isOpen(String deviceId) {
        return live.values().stream().anyMatch(relay -> relay.owner.deviceId().equals(deviceId));
    }

    /** Ends a relay that the phone did not open. An unknown id is ignored. */
    public void cancel(String id) {
        end(id, "The phone did not open it.");
    }

    /**
     * Ends a relay normally. An unknown id is ignored.
     *
     * @param reason text for people
     */
    public void end(String id, String reason) {
        T relay = live.get(id);
        if (relay != null) relay.end(CloseCode.NORMAL, reason);
    }

    /** Finds a relay for the socket of a phone. Empty if the id is not known or belongs to another phone. */
    public Optional<T> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(live.get(id)).filter(relay -> relay.owner.deviceId().equals(deviceId));
    }

    /**
     * Finds a relay for an admin. Empty if the id is not known or another login opened it.
     *
     * @param loginHash hash of the session token
     */
    public Optional<T> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(live.get(id)).filter(relay -> relay.owner.loginHash().equals(loginHash));
    }

    /** Ends the relay of a phone that was removed. */
    public void removeDevice(String deviceId) {
        end(deviceId, CloseCode.UNKNOWN_TARGET, "This phone was removed.");
    }

    private void end(String deviceId, int code, String reason) {
        for (T relay : live.values()) if (relay.owner.deviceId().equals(deviceId)) relay.end(code, reason);
    }
}
