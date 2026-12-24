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
 * the API does. Visits are kept in memory only. Methods may be called from any thread.
 */
public final class Visits {
    /**
     * One opening of the data of a phone.
     *
     * @param loginHash hash of the login that gave the password. No other one may use the visit
     * @param seen the kinds of data that are already logged, such as "files"
     */
    public record Visit(String deviceId, String userId, String loginHash, Set<String> seen) {}

    /** Most visits that are remembered. The oldest is forgotten first. */
    private static final int MAX = 200;

    private final EventLog events;
    /** The visits by id, oldest first. */
    private final Map<String, Visit> visits = new LinkedHashMap<>();

    public Visits(EventLog events) {
        this.events = events;
    }

    /**
     * Remembers a visit. Call it only after the password was checked.
     *
     * @param id new random id, also that of the {@link Browse}, if the phone opens one
     */
    public synchronized void open(String id, String deviceId, Session login) {
        visits.put(id, new Visit(deviceId, login.userId(), login.tokenHash(), new HashSet<>()));
        if (visits.size() > MAX) visits.remove(visits.keySet().iterator().next());
    }

    /** Finds a visit. Empty if the id is not known or another login opened it. */
    public synchronized Optional<Visit> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(visits.get(id)).filter(visit -> visit.loginHash().equals(loginHash));
    }

    /**
     * Logs the first look at each kind of data. An unknown id is ignored.
     *
     * @param kind the word for the command log: "files", "messages", "notifications" or "contacts"
     */
    public synchronized void looks(String id, String kind) {
        Visit visit = visits.get(id);
        if (visit != null && visit.seen().add(kind)) events.addSent("browse", kind, visit.deviceId(), visit.userId());
    }
}
