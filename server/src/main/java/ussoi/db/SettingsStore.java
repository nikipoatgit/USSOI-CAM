package ussoi.db;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** What admins change in the web UI. Read once at the start and kept in memory, because every reading asks for it. */
public final class SettingsStore {
    /** For all phones. keepDays counts for telemetry and events alike. */
    public record Logs(boolean telemetry, int keepDays) {}

    /** Without a username the password is the shared secret of a coturn server. */
    public record Turn(long id, String url, String username, String password) {
        /** The generated one would print the password. */
        @Override
        public String toString() {
            return "Turn[" + url + "]";
        }
    }

    public static final Logs DEFAULT_LOGS = new Logs(true, 14);
    private static final String TELEMETRY = "log.telemetry";
    private static final String KEEP_DAYS = "log.keepDays";

    private final Database db;
    private volatile Logs logs = DEFAULT_LOGS;

    public SettingsStore(Database db) {
        this.db = db;
    }

    /** Called once, before the server accepts anyone. */
    public void load() {
        logs = db.call(c -> new Logs(
                Sql.one(c, rs -> rs.getString(1), "SELECT value FROM settings WHERE key=?", TELEMETRY)
                        .map(Boolean::parseBoolean).orElse(DEFAULT_LOGS.telemetry),
                Sql.one(c, rs -> rs.getString(1), "SELECT value FROM settings WHERE key=?", KEEP_DAYS)
                        .map(Integer::parseInt).orElse(DEFAULT_LOGS.keepDays))).join();
    }

    public Logs logs() {
        return logs;
    }

    public CompletableFuture<Void> setLogs(Logs wanted) {
        return db.call(c -> {
            String put = "INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value";
            Sql.update(c, put, TELEMETRY, String.valueOf(wanted.telemetry));
            Sql.update(c, put, KEEP_DAYS, String.valueOf(wanted.keepDays));
            logs = wanted;
            return null;
        });
    }

    public CompletableFuture<List<Turn>> turnServers() {
        return db.call(c -> Sql.list(c, rs -> new Turn(rs.getLong("id"), rs.getString("url"), rs.getString("username"),
                rs.getString("password")), "SELECT * FROM turn_servers ORDER BY id"));
    }

    /** False if there are already that many. */
    public CompletableFuture<Boolean> addTurnServer(String url, String username, String password, int max) {
        return db.call(c -> Sql.update(c, "INSERT INTO turn_servers(url,username,password)"
                + " SELECT ?,?,? WHERE (SELECT count(*) FROM turn_servers)<?", url, username, password, max) == 1);
    }

    public CompletableFuture<Boolean> removeTurnServer(long id) {
        return db.call(c -> Sql.update(c, "DELETE FROM turn_servers WHERE id=?", id) == 1);
    }
}
