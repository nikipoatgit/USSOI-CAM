package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * What happened and who did it, in the events table. Telemetry has a table of its own, see {@link TelemetryLog}.
 * Writing never fails for the caller: a problem goes to the log of the server. Texts from outside are cleaned and cut.
 * Never pass passwords, tokens or data of a phone.
 */
public final class EventLog {
    public enum Level { INFO, WARN, ERROR }

    /**
     * A command that went to the phone.
     *
     * @param timestamp in ms since 1970
     * @param command the name of the request
     * @param detail its settings in words
     * @param result {@code ok}, {@code sent}, the error, or {@code null} if no answer was seen
     */
    public record Command(long id, long timestamp, String userId, String command, String detail, String result) {}

    /** What the rules of a phone noticed. The time is that of the phone. */
    public record Alert(long id, long timestamp, String message) {}

    /**
     * Something a user did, or tried to.
     *
     * @param component the part it is about; {@code request} for a command to a phone
     * @param message what happened in words, or the name of the command
     * @param detail settings of a command, else {@code null}
     * @param deviceName of the phone, {@code null} if it was about none or it was removed
     * @param result of a command, as in {@link Command}
     */
    public record Activity(long id, long timestamp, String userId, String component, String message, String detail,
                           String deviceName, String result) {}

    private static final String ALERT = "alert";
    /** The component of all rows that are commands. */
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

    /** Stores a request to the phone. Its result follows with {@link #setResult} under the same requestId. */
    public void addCommand(String command, String detail, String deviceId, String userId, String requestId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,detail,device_id,user_id,request_id)"
                        + " VALUES(?,?,?,?,?,?,?,?)", System.currentTimeMillis(), Level.INFO.name(), COMMAND,
                command, TextUtils.clean(detail, 1000), deviceId, userId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store command: {}", e.getMessage());
        });
    }

    /**
     * Stores what went to the phone on a socket of its own, such as lines typed in a shell. Nobody reports what became
     * of it, so the result is {@code sent}.
     */
    public void addSent(String command, String text, String deviceId, String userId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,detail,device_id,user_id,result)"
                        + " VALUES(?,?,?,?,?,?,?,?)", System.currentTimeMillis(), Level.INFO.name(), COMMAND,
                command, TextUtils.clean(text, 1000), deviceId, userId, "sent")).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store what was sent: {}", e.getMessage());
        });
    }

    /**
     * Stores the answer to a command. Only a command of the last 30 s without a result gets it.
     *
     * @param result {@code ok} or the error
     */
    public void setResult(String deviceId, String requestId, String result) {
        db.call(c -> Sql.update(c, "UPDATE events SET result=? WHERE at>? AND component=? AND device_id=? AND request_id=?"
                        + " AND result IS NULL", TextUtils.clean(result, 300),
                        System.currentTimeMillis() - ANSWER_LIMIT_MS, COMMAND,
                deviceId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store the result of a command: {}", e.getMessage());
        });
    }

    /**
     * Gives the commands of a phone, newest first.
     *
     * @param from in ms since 1970
     * @param to in ms since 1970, not included
     * @param beforeId the id of the last one to get the ones before it, {@link Long#MAX_VALUE} for the newest
     */
    public CompletableFuture<List<Command>> commands(String deviceId, long from, long to, long beforeId, int limit) {
        return db.call(c -> Sql.list(c, rs -> new Command(rs.getLong("id"), rs.getLong("at"), rs.getString("user_id"),
                        rs.getString("message"), rs.getString("detail"), rs.getString("result")),
                "SELECT * FROM events WHERE at>=? AND at<? AND id<? AND component=? AND device_id=? ORDER BY id DESC LIMIT ?",
                from, to, beforeId, COMMAND, deviceId, limit));
    }

    /**
     * Stores an event that is not a command, such as a login or a change by an admin.
     *
     * @param component the part it is about, such as {@code login}, {@code device} or {@code admin}
     * @param deviceId may be {@code null}, and so may userId and requestId
     */
    public void add(Level level, String component, String message, String deviceId, String userId, String requestId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,device_id,user_id,request_id)"
                        + " VALUES(?,?,?,?,?,?,?)", System.currentTimeMillis(), level.name(), component,
                TextUtils.clean(message, 500), deviceId, userId, requestId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store event: {}", e.getMessage());
        });
    }

    /** Stores what a rule of a phone noticed, at the time it happened. */
    public void addAlert(long at, String message, String deviceId) {
        db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message,device_id) VALUES(?,?,?,?,?)", at,
                Level.WARN.name(), ALERT, TextUtils.clean(message, 500), deviceId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store an alert: {}", e.getMessage());
        });
    }

    /** Gives the alerts of a phone that were stored before {@code beforeId}, newest first. */
    public CompletableFuture<List<Alert>> alerts(String deviceId, long beforeId, int limit) {
        return db.call(c -> Sql.list(c, rs -> new Alert(rs.getLong("id"), rs.getLong("at"), rs.getString("message")),
                "SELECT id,at,message FROM events WHERE component='" + ALERT + "' AND device_id=? AND id<?"
                        + " ORDER BY id DESC LIMIT ?", deviceId, beforeId, limit));
    }

    /**
     * Gives what users did, on all phones and on the server, newest first. Failed logins are among them.
     *
     * @param userId only of this user, or {@code null} for all
     */
    public CompletableFuture<List<Activity>> activity(String userId, long beforeId, int limit) {
        return db.call(c -> Sql.list(c, rs -> new Activity(rs.getLong("id"), rs.getLong("at"), rs.getString("user_id"),
                        rs.getString("component"), rs.getString("message"), rs.getString("detail"),
                        rs.getString("device_name"), rs.getString("result")),
                "SELECT e.*,d.name AS device_name FROM events e LEFT JOIN devices d USING(device_id)"
                        + " WHERE e.user_id IS NOT NULL AND (? IS NULL OR e.user_id=?) AND e.id<? ORDER BY e.id DESC LIMIT ?",
                userId, userId, beforeId, limit));
    }

    /** Deletes events that are older than the days set by an admin. */
    public void prune() {
        db.call(c -> Sql.update(c, "DELETE FROM events WHERE at<?",
                System.currentTimeMillis() - TimeUnit.DAYS.toMillis(settings.logSettings().retentionDays())))
                .whenComplete((n, e) -> {
                    if (e != null) log.warn("cannot prune events: {}", e.getMessage());
                    else if (n > 0) log.info("pruned {} old events", n);
                });
    }
}
