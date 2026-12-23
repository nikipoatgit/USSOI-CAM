package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;

import java.time.Duration;

/** What happened and who did it, kept for 14 days in the events table. Not for telemetry. */
public final class EventLog {
    public enum Level { INFO, WARN, ERROR }

    public static final Duration KEEP = Duration.ofDays(14);
    private static final Logger log = LoggerFactory.getLogger(EventLog.class);

    private final Database db;

    public EventLog(Database db) {
        this.db = db;
    }

    public void add(Level level, String component, String message, String deviceId, String userId, String requestId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,device_id,user_id,request_id)"
                        + " VALUES(?,?,?,?,?,?,?)", System.currentTimeMillis(), level.name(), component,
                Text.clean(message, 500), deviceId, userId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store event: {}", e.getMessage());
        });
    }

    public void prune() {
        db.call(c -> Sql.update(c, "DELETE FROM events WHERE at<?", System.currentTimeMillis() - KEEP.toMillis()))
                .whenComplete((n, e) -> {
                    if (e != null) log.warn("cannot prune events: {}", e.getMessage());
                    else if (n > 0) log.info("pruned {} old events", n);
                });
    }
}
