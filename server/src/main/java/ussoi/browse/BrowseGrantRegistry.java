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
     */
    public record Grant(String deviceId, String userId, String loginHash, Set<String> seen) {}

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
     */
    public synchronized void open(String id, String deviceId, Session login) {
        grants.put(id, new Grant(deviceId, login.userId(), login.tokenHash(), new HashSet<>()));
        if (grants.size() > MAX) grants.remove(grants.keySet().iterator().next());
    }

    /** Finds a grant. Empty if the id is not known or another login opened it. */
    public synchronized Optional<Grant> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(grants.get(id)).filter(grant -> grant.loginHash().equals(loginHash));
    }

    /**
     * Logs the first look at each kind of data. An unknown id is ignored.
     *
     * @param kind the word for the command log: "files", "messages", "notifications" or "contacts"
     */
    public synchronized void logAccess(String id, String kind) {
        Grant grant = grants.get(id);
        if (grant != null && grant.seen().add(kind)) events.addSent("browse", kind, grant.deviceId(), grant.userId());
    }
}
