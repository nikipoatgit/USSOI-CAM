package ussoi.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** What admins change in the web UI, for one workspace. Read once at the start and kept in memory, because every reading asks for it. */
public final class SettingsStore {
    /** For all phones. keepDays counts for telemetry and events alike. */
    public record Logs(boolean telemetry, int keepDays) {}

    /**
     * One server, which may have several addresses, STUN and TURN. Without a username the password is the shared secret
     * of a coturn server. With STUN addresses only, both are empty. The id of a new one does not count.
     */
    public record Turn(long id, String name, List<String> urls, String username, String password) {
        public boolean stunOnly() {
            return urls.stream().allMatch(url -> url.startsWith("stun"));
        }

        /** The generated one would print the password. */
        @Override
        public String toString() {
            return "Turn[" + name + "]";
        }
    }

    public enum Adding { DONE, NAME_TAKEN, TOO_MANY }

    public static final Logs DEFAULT_LOGS = new Logs(true, 14);
    private static final String TELEMETRY = "log.telemetry";
    private static final String KEEP_DAYS = "log.keepDays";

    private final Database db;
    private final long workspace;
    private volatile Logs logs = DEFAULT_LOGS;

    public SettingsStore(Database db, long workspace) {
        this.db = db;
        this.workspace = workspace;
    }

    /** Called once, before the server accepts anyone. */
    public void load() {
        logs = db.call(c -> new Logs(
                value(c, TELEMETRY).map(Boolean::parseBoolean).orElse(DEFAULT_LOGS.telemetry),
                value(c, KEEP_DAYS).map(Integer::parseInt).orElse(DEFAULT_LOGS.keepDays))).join();
    }

    private Optional<String> value(Connection c, String key) throws SQLException {
        return Sql.one(c, rs -> rs.getString(1), "SELECT value FROM settings WHERE workspace_id=? AND key=?", workspace, key);
    }

    public Logs logs() {
        return logs;
    }

    public CompletableFuture<Void> setLogs(Logs wanted) {
        return db.call(c -> {
            String put = "INSERT INTO settings(workspace_id,key,value) VALUES(?,?,?)"
                    + " ON CONFLICT(workspace_id,key) DO UPDATE SET value=excluded.value";
            Sql.update(c, put, workspace, TELEMETRY, String.valueOf(wanted.telemetry));
            Sql.update(c, put, workspace, KEEP_DAYS, String.valueOf(wanted.keepDays));
            logs = wanted;
            return null;
        });
    }

    public CompletableFuture<List<Turn>> turnServers() {
        return db.call(c -> Sql.list(c, rs -> new Turn(rs.getLong("id"), rs.getString("name"), rs.getString("url").lines().toList(),
                        rs.getString("username"), rs.getString("password")),
                "SELECT * FROM turn_servers WHERE workspace_id=? ORDER BY id", workspace));
    }

    /** Adds all of them or none. */
    public CompletableFuture<Adding> addTurnServers(List<Turn> servers, int max) {
        return db.callAtomic(c -> {
            for (Turn t : servers) {
                if (count(c, "SELECT count(*) FROM turn_servers WHERE workspace_id=? AND name=?", workspace, t.name) > 0) {
                    return Adding.NAME_TAKEN;
                }
            }
            if (count(c, "SELECT count(*) FROM turn_servers WHERE workspace_id=?", workspace) + servers.size() > max) {
                return Adding.TOO_MANY;
            }
            for (Turn t : servers) {
                Sql.update(c, "INSERT INTO turn_servers(workspace_id,name,url,username,password) VALUES(?,?,?,?,?)",
                        workspace, t.name, String.join("\n", t.urls), t.username, t.password); // a url has no line break
            }
            return Adding.DONE;
        });
    }

    private static int count(Connection c, String sql, Object... args) throws SQLException {
        return Sql.one(c, rs -> rs.getInt(1), sql, args).orElseThrow();
    }

    /** The name of the removed one, empty if there is none with this id. */
    public CompletableFuture<Optional<String>> removeTurnServer(long id) {
        return db.call(c -> {
            Optional<String> name = Sql.one(c, rs -> rs.getString(1),
                    "DELETE FROM turn_servers WHERE id=? AND workspace_id=? RETURNING name", id, workspace);
            Database.forgetDeleted(c);
            return name;
        });
    }
}
