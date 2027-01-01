package ussoi.browse;

import ussoi.db.EventLog;
import ussoi.db.UserStore.Session;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Who gave the password for the data of a phone. It allows to read what is saved, also while the phone is offline and
 * after its connection has ended, for as long as the login lasts. This class does not check that the login still lasts;
 * the API does. Grants are kept in memory only. Methods may be called from any thread.
 */
public final class BrowseGrantRegistry {
    /**
     * The right to see the data of one phone, given by one opening.
     *
     * @param loginHash hash of the login that gave the password. No other one may use the grant
     * @param seen the kinds of data that are already logged, such as "files"
     * @param browserKey encrypts what the browser gets, see {@link ussoi.auth.FrameCipher}. Never log it
     * @param phoneKey the same for the phone, or {@code null} before it is asked and for an app that does not encrypt
     */
    public record Grant(String deviceId, String userId, String loginHash, Set<String> seen, byte[] browserKey,
                        byte[] phoneKey) {}

    /** Most grants that are remembered. The oldest is forgotten first. */
    private static final int MAX = 200;

    private final EventLog events;
    /** The grants by id, oldest first. */
    private final Map<String, Grant> grants = new LinkedHashMap<>();

    public BrowseGrantRegistry(EventLog events) {
        this.events = events;
    }

    /**
     * Remembers a grant. Call it only after the password was checked.
     *
     * @param id new random id, also that of the {@link BrowseSession}, if the phone opens one
     * @param browserKey the key that the browser made for this opening
     */
    public synchronized void open(String id, String deviceId, Session login, byte[] browserKey) {
        grants.put(id, new Grant(deviceId, login.userId(), login.tokenHash(), new HashSet<>(), browserKey, null));
        if (grants.size() > MAX) grants.remove(grants.keySet().iterator().next());
    }

    /** Sets the key that the phone is sent, before its {@link BrowseSession} is created. */
    public synchronized void usePhoneKey(String id, byte[] phoneKey) {
        grants.computeIfPresent(id, (same, g) -> new Grant(g.deviceId(), g.userId(), g.loginHash(), g.seen(), g.browserKey(), phoneKey));
    }

    /** Finds a grant. Empty if the id is not known or another login opened it. */
    public synchronized Optional<Grant> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(grants.get(id)).filter(grant -> grant.loginHash().equals(loginHash));
    }

    /**
     * Logs the first look at each kind of data. An unknown id is ignored.
     *
     * @param kind the word for the command log: "files", "messages", "calls", "notifications" or "contacts"
     */
    public synchronized void logAccess(String id, String kind) {
        Grant grant = grants.get(id);
        if (grant != null && grant.seen().add(kind)) events.addSent("browse", kind, grant.deviceId(), grant.userId());
    }
}
