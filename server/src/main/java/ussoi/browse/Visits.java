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
 * after its connection has ended, for as long as the login lasts.
 */
public final class Visits {
    public record Visit(String deviceId, String userId, String loginHash, Set<String> seen) {}

    private static final int MAX = 200;

    private final EventLog events;
    /** Oldest first. */
    private final Map<String, Visit> visits = new LinkedHashMap<>();

    public Visits(EventLog events) {
        this.events = events;
    }

    /** @param id also that of the Browse, if the phone opens one */
    public synchronized void open(String id, String deviceId, Session login) {
        visits.put(id, new Visit(deviceId, login.userId(), login.tokenHash(), new HashSet<>()));
        if (visits.size() > MAX) visits.remove(visits.keySet().iterator().next());
    }

    public synchronized Optional<Visit> ofLogin(String id, String loginHash) {
        return Optional.ofNullable(visits.get(id)).filter(visit -> visit.loginHash().equals(loginHash));
    }

    /** Logs the first look at each kind of data. */
    public synchronized void looks(String id, String kind) {
        Visit visit = visits.get(id);
        if (visit != null && visit.seen().add(kind)) events.addSent("browse", kind, visit.deviceId(), visit.userId());
    }
}
