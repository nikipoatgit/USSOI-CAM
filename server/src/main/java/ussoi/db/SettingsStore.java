package ussoi.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * What admins change in the web UI, for one workspace.
 * The log settings are read once at the start and kept in memory, because every reading asks for them. TURN servers are
 * read from the database each time; {@code IceServerProvider} keeps those in memory.
 */
public final class SettingsStore {
    /**
     * The log settings, for all phones. telemetryEnabled says whether readings are stored. retentionDays counts for
     * telemetry and events alike.
     */
    public record LogSettings(boolean telemetryEnabled, int retentionDays) {}

    /**
     * One server, which may have several addresses, STUN and TURN.
     * Without a username the password is the shared secret of a coturn server. With STUN addresses only, both are
     * empty. The id of a new one does not count.
     */
    public record TurnServerConfig(long id, String name, List<String> urls, String username, String password) {
        /** True if no address is a TURN server, so that there is no login. */
        public boolean stunOnly() {
            return urls.stream().allMatch(url -> url.startsWith("stun"));
        }

        /** The generated one would print the password. */
        @Override
        public String toString() {
            return "TurnServerConfig[" + name + "]";
        }
    }

    /** What became of adding TURN servers. Unless it is DONE, none was added. */
    public enum AddResult { DONE, NAME_TAKEN, TOO_MANY }

    public static final LogSettings DEFAULT_LOG_SETTINGS = new LogSettings(true, 14);
    private static final String TELEMETRY = "log.telemetry";
    private static final String RETENTION_DAYS = "log.keepDays";
    private static final String PUSH_KEY = "alerts.pushKey";

    private final Database db;
    private final long workspace;
    private volatile LogSettings logs = DEFAULT_LOG_SETTINGS;

    /**
     * Call {@link #load} before the first use.
     *
     * @param workspace the id from {@link Database#currentWorkspace}
     */
    public SettingsStore(Database db, long workspace) {
        this.db = db;
        this.workspace = workspace;
    }

    /** Reads the log settings and waits for them. Called once, before the server accepts anyone. */
    public void load() {
        logs = db.call(c -> new LogSettings(
                value(c, TELEMETRY).map(Boolean::parseBoolean).orElse(DEFAULT_LOG_SETTINGS.telemetryEnabled),
                value(c, RETENTION_DAYS).map(Integer::parseInt).orElse(DEFAULT_LOG_SETTINGS.retentionDays))).join();
    }

    private Optional<String> value(Connection c, String key) throws SQLException {
        return Sql.one(c, rs -> rs.getString(1), "SELECT value FROM settings WHERE workspace_id=? AND key=?", workspace, key);
    }

    /**
     * Gives the secret key that signs the alerts to browsers.
     *
     * @param make makes it if there is none yet
     */
    public CompletableFuture<String> pushKey(Supplier<String> make) {
        return db.call(c -> {
            Optional<String> known = value(c, PUSH_KEY);
            if (known.isPresent()) return known.get();
            String fresh = make.get();
            Sql.update(c, "INSERT INTO settings(workspace_id,key,value) VALUES(?,?,?)", workspace, PUSH_KEY, fresh);
            return fresh;
        });
    }

    /** Gives the log settings from memory. Any thread may call it. */
    public LogSettings logSettings() {
        return logs;
    }

    /** Stores the log settings. They count at once, but old logs stay until the next prune. */
    public CompletableFuture<Void> setLogSettings(LogSettings wanted) {
        return db.call(c -> {
            String put = "INSERT INTO settings(workspace_id,key,value) VALUES(?,?,?)"
                    + " ON CONFLICT(workspace_id,key) DO UPDATE SET value=excluded.value";
            Sql.update(c, put, workspace, TELEMETRY, String.valueOf(wanted.telemetryEnabled));
            Sql.update(c, put, workspace, RETENTION_DAYS, String.valueOf(wanted.retentionDays));
            logs = wanted;
            return null;
        });
    }

    /**
     * Gives the TURN servers that admins added, with their passwords, oldest first. The one of the config file is not
     * here.
     */
    public CompletableFuture<List<TurnServerConfig>> turnServers() {
        return db.call(c -> Sql.list(c, rs -> new TurnServerConfig(rs.getLong("id"), rs.getString("name"),
                rs.getString("url").lines().toList(),
                        rs.getString("username"), rs.getString("password")),
                "SELECT * FROM turn_servers WHERE workspace_id=? ORDER BY id", workspace));
    }

    /**
     * Adds all of them or none.
     *
     * @param max how many the workspace may have in the end
     */
    public CompletableFuture<AddResult> addTurnServers(List<TurnServerConfig> servers, int max) {
        return db.callAtomic(c -> {
            for (TurnServerConfig t : servers) {
                if (count(c, "SELECT count(*) FROM turn_servers WHERE workspace_id=? AND name=?", workspace, t.name) > 0) {
                    return AddResult.NAME_TAKEN;
                }
            }
            if (count(c, "SELECT count(*) FROM turn_servers WHERE workspace_id=?", workspace) + servers.size() > max) {
                return AddResult.TOO_MANY;
            }
            for (TurnServerConfig t : servers) {
                Sql.update(c, "INSERT INTO turn_servers(workspace_id,name,url,username,password) VALUES(?,?,?,?,?)",
                        workspace, t.name, String.join("\n", t.urls), t.username, t.password); // a url has no line break
            }
            return AddResult.DONE;
        });
    }

    private static int count(Connection c, String sql, Object... args) throws SQLException {
        return Sql.one(c, rs -> rs.getInt(1), sql, args).orElseThrow();
    }

    /**
     * Removes a TURN server, and its password also from the write-ahead log.
     *
     * @return the name of the removed one, empty if there is none with this id
     */
    public CompletableFuture<Optional<String>> removeTurnServer(long id) {
        return db.call(c -> {
            Optional<String> name = Sql.one(c, rs -> rs.getString(1),
                    "DELETE FROM turn_servers WHERE id=? AND workspace_id=? RETURNING name", id, workspace);
            Database.forgetDeleted(c);
            return name;
        });
    }
}
