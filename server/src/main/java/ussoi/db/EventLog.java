package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** What happened and who did it, in the events table. Telemetry has a table of its own. */
public final class EventLog {
    public enum Level { INFO, WARN, ERROR }

    /** A command that went to the phone. result is null if no answer was seen. */
    public record Command(long id, long at, String userId, String command, String detail, String result) {}

    private static final String COMMAND = "request";
    /** Longer than any request waits for its answer. */
    private static final long ANSWER_LIMIT_MS = 30_000;
    private static final Logger log = LoggerFactory.getLogger(EventLog.class);

    private final Database db;
    private final SettingsStore settings;

    public EventLog(Database db, SettingsStore settings) {
        this.db = db;
        this.settings = settings;
    }

    public void addCommand(String command, String detail, String deviceId, String userId, String requestId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,detail,device_id,user_id,request_id)"
                        + " VALUES(?,?,?,?,?,?,?,?)", System.currentTimeMillis(), Level.INFO.name(), COMMAND,
                command, Text.clean(detail, 1000), deviceId, userId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store command: {}", e.getMessage());
        });
    }

    /** What went to the phone on a socket of its own, such as lines typed in a shell. Nobody reports what became of it. */
    public void addSent(String command, String text, String deviceId, String userId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,detail,device_id,user_id,result)"
                        + " VALUES(?,?,?,?,?,?,?,?)", System.currentTimeMillis(), Level.INFO.name(), COMMAND,
                command, Text.clean(text, 1000), deviceId, userId, "sent")).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store what was sent: {}", e.getMessage());
        });
    }

    public void setResult(String deviceId, String requestId, String result) {
        db.call(c -> Sql.update(c, "UPDATE events SET result=? WHERE at>? AND component=? AND device_id=? AND request_id=?"
                        + " AND result IS NULL", Text.clean(result, 300), System.currentTimeMillis() - ANSWER_LIMIT_MS, COMMAND,
                deviceId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store the result of a command: {}", e.getMessage());
        });
    }

    /** Newest first. Pass the id of the last one to get the ones before it. */
    public CompletableFuture<List<Command>> commands(String deviceId, long from, long to, long beforeId, int limit) {
        return db.call(c -> Sql.list(c, rs -> new Command(rs.getLong("id"), rs.getLong("at"), rs.getString("user_id"),
                        rs.getString("message"), rs.getString("detail"), rs.getString("result")),
                "SELECT * FROM events WHERE at>=? AND at<? AND id<? AND component=? AND device_id=? ORDER BY id DESC LIMIT ?",
                from, to, beforeId, COMMAND, deviceId, limit));
    }

    public void add(Level level, String component, String message, String deviceId, String userId, String requestId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,device_id,user_id,request_id)"
                        + " VALUES(?,?,?,?,?,?,?)", System.currentTimeMillis(), level.name(), component,
                Text.clean(message, 500), deviceId, userId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store event: {}", e.getMessage());
        });
    }

    public void prune() {
        db.call(c -> Sql.update(c, "DELETE FROM events WHERE at<?", System.currentTimeMillis() - TimeUnit.DAYS.toMillis(settings.logs().keepDays())))
                .whenComplete((n, e) -> {
                    if (e != null) log.warn("cannot prune events: {}", e.getMessage());
                    else if (n > 0) log.info("pruned {} old events", n);
                });
    }
}
