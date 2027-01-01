package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * SQLite with one connection, used only by one thread. Callers never block.
 * Work runs in the order in which it was given, so a read sees every write that was asked for before it. Futures
 * complete on the database thread: do nothing slow in their callbacks. {@code Server} creates it, opens it first and
 * closes it last.
 */
public final class Database implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(Database.class);

    /** Entry n upgrades version n to n+1. Never change an entry that has been released. */
    static final List<String> MIGRATIONS = List.of("""
            CREATE TABLE users (
              user_id TEXT PRIMARY KEY, name TEXT NOT NULL, password_hash TEXT NOT NULL,
              role TEXT NOT NULL, created_at INTEGER NOT NULL);
            CREATE TABLE sessions (
              token_hash TEXT PRIMARY KEY,
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              expires_at INTEGER NOT NULL);
            CREATE TABLE rooms (
              room_id TEXT PRIMARY KEY, name TEXT NOT NULL, password_hash TEXT NOT NULL);
            CREATE TABLE devices (
              device_id TEXT PRIMARY KEY,
              room_id TEXT NOT NULL REFERENCES rooms ON DELETE CASCADE,
              name TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE, last_seen_at INTEGER NOT NULL,
              last_hello BLOB, last_state BLOB);
            CREATE TABLE tunnels (
              device_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,
              tunnel_id TEXT NOT NULL, name TEXT NOT NULL, token TEXT NOT NULL UNIQUE,
              PRIMARY KEY (device_id, tunnel_id));
            CREATE TABLE events (
              id INTEGER PRIMARY KEY, at INTEGER NOT NULL, level TEXT NOT NULL, component TEXT NOT NULL,
              message TEXT NOT NULL, device_id TEXT, user_id TEXT, request_id TEXT);
            CREATE INDEX events_at ON events (at);
            """, """
            DROP TABLE tunnels;
            CREATE TABLE tunnels (
              device_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,
              tunnel_id TEXT NOT NULL, name TEXT NOT NULL,
              PRIMARY KEY (device_id, tunnel_id));
            CREATE TABLE tunnel_tokens (
              token TEXT PRIMARY KEY,
              device_id TEXT NOT NULL, tunnel_id TEXT NOT NULL,
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              UNIQUE (device_id, tunnel_id, user_id),
              FOREIGN KEY (device_id, tunnel_id) REFERENCES tunnels ON DELETE CASCADE);
            """, """
            CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE turn_servers (
              id INTEGER PRIMARY KEY, url TEXT NOT NULL, username TEXT NOT NULL, password TEXT NOT NULL);
            CREATE TABLE telemetry (
              device_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,
              at INTEGER NOT NULL, reading BLOB NOT NULL,
              PRIMARY KEY (device_id, at)) WITHOUT ROWID;
            ALTER TABLE events ADD COLUMN detail TEXT;
            ALTER TABLE events ADD COLUMN result TEXT;
            """, """
            CREATE TABLE workspaces (id INTEGER PRIMARY KEY);
            INSERT INTO workspaces(id) VALUES(1);
            ALTER TABLE settings RENAME TO old_settings;
            CREATE TABLE settings (
              workspace_id INTEGER NOT NULL REFERENCES workspaces ON DELETE CASCADE,
              key TEXT NOT NULL, value TEXT NOT NULL,
              PRIMARY KEY (workspace_id, key));
            INSERT INTO settings SELECT 1, key, value FROM old_settings;
            DROP TABLE old_settings;
            ALTER TABLE turn_servers RENAME TO old_turn_servers;
            CREATE TABLE turn_servers (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              workspace_id INTEGER NOT NULL REFERENCES workspaces ON DELETE CASCADE,
              name TEXT NOT NULL COLLATE NOCASE, url TEXT NOT NULL, username TEXT NOT NULL, password TEXT NOT NULL,
              UNIQUE (workspace_id, name));
            INSERT INTO turn_servers SELECT id, 1, 'TURN ' || id, url, username, password FROM old_turn_servers;
            DROP TABLE old_turn_servers;
            """, """
            ALTER TABLE rooms RENAME COLUMN room_id TO room_key;
            ALTER TABLE devices RENAME COLUMN room_id TO room_key;
            PRAGMA defer_foreign_keys=ON;
            ALTER TABLE rooms ADD COLUMN room_id TEXT NOT NULL DEFAULT '';
            UPDATE rooms SET room_id=room_key;
            UPDATE rooms SET room_key=lower(hex(randomblob(16)));
            UPDATE devices SET room_key=(SELECT r.room_key FROM rooms r WHERE r.room_id=devices.room_key);
            CREATE UNIQUE INDEX rooms_id ON rooms (room_id);
            UPDATE rooms SET name=name || ' (' || room_id || ')' WHERE EXISTS
              (SELECT 1 FROM rooms o WHERE o.name=rooms.name COLLATE NOCASE AND o.rowid<rooms.rowid);
            UPDATE rooms SET name=name || ' ' || room_key WHERE EXISTS
              (SELECT 1 FROM rooms o WHERE o.name=rooms.name COLLATE NOCASE AND o.rowid<rooms.rowid);
            CREATE UNIQUE INDEX rooms_name ON rooms (name COLLATE NOCASE);
            ALTER TABLE users ADD COLUMN all_rooms INTEGER NOT NULL DEFAULT 1;
            CREATE TABLE user_rooms (
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              room_key TEXT NOT NULL REFERENCES rooms ON DELETE CASCADE,
              PRIMARY KEY (user_id, room_key));
            """, """
            CREATE TABLE saved_lists (
              device_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,
              kind TEXT NOT NULL, key TEXT NOT NULL,
              data BLOB NOT NULL, fingerprint BLOB NOT NULL, saved_at INTEGER NOT NULL,
              PRIMARY KEY (device_id, kind, key));
            CREATE TABLE saved_items (
              device_id TEXT NOT NULL REFERENCES devices ON DELETE CASCADE,
              kind TEXT NOT NULL, id INTEGER NOT NULL, at INTEGER NOT NULL,
              group_id INTEGER NOT NULL, showing INTEGER NOT NULL, data BLOB NOT NULL,
              PRIMARY KEY (device_id, kind, id, at));
            CREATE INDEX saved_items_by_time ON saved_items (device_id, kind, group_id, at, id);
            """, """
            CREATE TABLE device_numbers (
              nr INTEGER PRIMARY KEY AUTOINCREMENT,
              device_id TEXT NOT NULL UNIQUE REFERENCES devices ON DELETE CASCADE);
            INSERT INTO device_numbers(device_id) SELECT device_id FROM devices;
            ALTER TABLE telemetry RENAME TO old_telemetry;
            CREATE TABLE telemetry (
              device_nr INTEGER NOT NULL REFERENCES device_numbers ON DELETE CASCADE,
              at INTEGER NOT NULL, reading BLOB NOT NULL,
              PRIMARY KEY (device_nr, at)) WITHOUT ROWID;
            INSERT INTO telemetry SELECT nr, at, reading
              FROM device_numbers JOIN old_telemetry USING (device_id) ORDER BY nr, at;
            DROP TABLE old_telemetry;
            ALTER TABLE saved_items RENAME TO old_saved_items;
            CREATE TABLE saved_items (
              device_nr INTEGER NOT NULL REFERENCES device_numbers ON DELETE CASCADE,
              kind TEXT NOT NULL, id INTEGER NOT NULL, at INTEGER NOT NULL,
              group_id INTEGER NOT NULL, showing INTEGER NOT NULL, data BLOB NOT NULL,
              PRIMARY KEY (device_nr, kind, id, at)) WITHOUT ROWID;
            INSERT INTO saved_items SELECT nr, kind, id, at, group_id, showing, data
              FROM device_numbers JOIN old_saved_items USING (device_id) ORDER BY nr, kind, id, at;
            DROP TABLE old_saved_items;
            CREATE INDEX saved_items_by_time ON saved_items (device_nr, kind, group_id, at, id);
            CREATE INDEX saved_items_showing ON saved_items (device_nr, kind, id) WHERE showing=1;
            """, """
            ALTER TABLE devices ADD COLUMN android_id TEXT;
            """, """
            ALTER TABLE tunnels ADD COLUMN port INTEGER;
            ALTER TABLE tunnels ADD COLUMN port_open_to TEXT NOT NULL DEFAULT 'off';
            CREATE UNIQUE INDEX tunnels_port ON tunnels (port);
            """,
            // Nothing to change. From here on saved data is encrypted by SavedDataStore, which an older server cannot read.
            "", """
            ALTER TABLE users ADD COLUMN two_step_secret BLOB;
            ALTER TABLE users ADD COLUMN two_step_last INTEGER NOT NULL DEFAULT 0;
            CREATE TABLE push_subscriptions (
              endpoint TEXT PRIMARY KEY,
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              public_key TEXT NOT NULL, auth TEXT NOT NULL, created_at INTEGER NOT NULL);
            CREATE INDEX push_subscriptions_user ON push_subscriptions (user_id);
            CREATE INDEX events_alerts ON events (device_id, id) WHERE component='alert';
            """, """
            CREATE TABLE mcp_links (
              device_id TEXT PRIMARY KEY REFERENCES devices ON DELETE CASCADE,
              token_hash TEXT NOT NULL UNIQUE, token BLOB NOT NULL,
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              enabled INTEGER NOT NULL, can_control INTEGER NOT NULL, last_used_at INTEGER NOT NULL DEFAULT 0);
            CREATE INDEX mcp_links_user ON mcp_links (user_id);
            """, """
            CREATE TABLE mcp_shared (
              id INTEGER PRIMARY KEY CHECK (id=1), token_hash TEXT NOT NULL, token BLOB NOT NULL,
              user_id TEXT NOT NULL REFERENCES users ON DELETE CASCADE,
              enabled INTEGER NOT NULL, can_control INTEGER NOT NULL, last_used_at INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE mcp_shared_devices (device_id TEXT PRIMARY KEY REFERENCES devices ON DELETE CASCADE);
            """, """
            ALTER TABLE mcp_links ADD COLUMN pictures INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE mcp_links ADD COLUMN files INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE mcp_links ADD COLUMN shell INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE mcp_shared ADD COLUMN pictures INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE mcp_shared ADD COLUMN files INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE mcp_shared ADD COLUMN shell INTEGER NOT NULL DEFAULT 0;
            """);

    private static final String BACKUP = "ussoi-schema-";
    private static final Duration KEEP_BACKUP = Duration.ofDays(30);

    /** SQL to run on the database thread. Do not keep the connection after the work is done. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("db").factory());
    private Connection connection;

    /**
     * Opens the file and brings its schema up to date, after a copy of the old one. Called once, before the server
     * accepts anyone.
     *
     * @param dataDir folder of {@code ussoi.db}; it is created, readable only by its owner, if it is missing
     * @throws SQLException also if a newer server has written the database
     */
    public void open(Path dataDir) throws IOException, SQLException {
        createPrivateDirectory(dataDir);
        setAsideVersion2(dataDir);
        connection = DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("ussoi.db"));
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=NORMAL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA secure_delete=ON");  // a removed TURN password must not stay in the file
        }
        deleteOldBackups(dataDir);
        if (migrate(dataDir)) compact();
        forgetDeleted(connection);
    }

    /** Gives the space that a migration freed back to the disk. The server also works without it. */
    private void compact() {
        try (Statement st = connection.createStatement()) {
            st.execute("VACUUM");
        } catch (SQLException e) {
            log.warn("cannot make the database file smaller: {}", e.getMessage());
        }
    }

    /**
     * Empties the write-ahead log into the database file. Old pages with a removed password would otherwise stay in the
     * write-ahead log and the file for a while.
     * Call it on the database thread and outside a transaction.
     */
    static void forgetDeleted(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
    }

    /** Gives the id of the workspace this server works for. There is only one so far. */
    public CompletableFuture<Long> currentWorkspace() {
        return call(c -> Sql.one(c, rs -> rs.getLong(1), "SELECT id FROM workspaces ORDER BY id LIMIT 1").orElseThrow());
    }

    /**
     * Runs work on the database thread. Each statement is saved on its own, see {@link #callAtomic} for all or nothing.
     *
     * @return the result, or a failure: {@link DatabaseException} for a problem with SQL,
     *     {@link RejectedExecutionException} after {@link #close}
     */
    public <T> CompletableFuture<T> call(Work<T> work) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return work.run(connection);
                } catch (SQLException e) {
                    throw new DatabaseException(e);
                }
            }, executor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Runs work like {@link #call}, but in one transaction: all of the work counts or nothing. */
    public <T> CompletableFuture<T> callAtomic(Work<T> work) {
        return call(c -> {
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        });
    }

    /** Takes no more work, waits up to 5 s for what was asked for, and closes the file. */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) log.warn("database work still running at shutdown");
            if (connection != null) connection.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (SQLException e) {
            log.warn("cannot close the database: {}", e.getMessage());
        }
    }

    /**
     * Runs the missing entries of {@link #MIGRATIONS} in one transaction, so that a failure leaves the old schema. An
     * existing database is copied before.
     *
     * @return true if a database that was there before has changed
     */
    private boolean migrate(Path dataDir) throws IOException, SQLException {
        int version;
        try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            version = rs.getInt(1);
        }
        if (version > MIGRATIONS.size()) {
            throw new SQLException("The database was written by a newer server (schema " + version
                    + ", this one knows " + MIGRATIONS.size() + "). Update the server, or go back to a copy: "
                    + "server/documentation/update.md.");
        }
        if (version == MIGRATIONS.size()) return false;
        boolean changes = version > 0;
        if (changes) backUp(dataDir, version);
        connection.setAutoCommit(false);
        try (Statement st = connection.createStatement()) {
            for (String migration : MIGRATIONS.subList(version, MIGRATIONS.size())) {
                for (String sql : migration.split(";")) {
                    if (!sql.isBlank()) st.execute(sql);
                }
            }
            st.execute("PRAGMA user_version=" + MIGRATIONS.size());
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
        log.info("database schema went from version {} to {}", version, MIGRATIONS.size());
        return changes;
    }

    /**
     * Copies the whole database to {@code ussoi-schema-N.db}, where N is its schema version, for going back to an older
     * server. Without the copy there is no migration, so a full disk stops the start.
     */
    private void backUp(Path dataDir, int version) throws IOException, SQLException {
        Path copy = dataDir.resolve(BACKUP + version + ".db");
        Files.deleteIfExists(copy);
        // Made here, so that it is private from the start. SQLite accepts an empty file.
        if (dataDir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(copy, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        try (PreparedStatement st = connection.prepareStatement("VACUUM INTO ?")) {
            st.setString(1, copy.toString());
            st.execute();
        } catch (SQLException e) {
            Files.deleteIfExists(copy);
            throw new SQLException("The database needs an update, but it could not be copied before: " + e.getMessage(), e);
        }
        log.info("copied the database to {} before updating it", copy.getFileName());
    }

    /** Deletes the copies of {@link #backUp} after {@link #KEEP_BACKUP}, because they still hold deleted passwords. */
    private static void deleteOldBackups(Path dataDir) throws IOException {
        try (DirectoryStream<Path> copies = Files.newDirectoryStream(dataDir, BACKUP + "*.db")) {
            for (Path copy : copies) {
                if (Files.getLastModifiedTime(copy).toInstant().isAfter(Instant.now().minus(KEEP_BACKUP))) continue;
                Files.delete(copy);
                log.info("deleted the old copy {}", copy.getFileName());
            }
        }
    }

    /** Creates the folder for its owner only, where the file system can do that. An existing one stays as it is. */
    private static void createPrivateDirectory(Path dir) throws IOException {
        if (Files.isDirectory(dir)) return;
        Files.createDirectories(dir);
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        }
    }

    /** Versions 1 and 2 used users.db. Version 3 starts fresh in ussoi.db. */
    private static void setAsideVersion2(Path dir) throws IOException {
        Path old = dir.resolve("users.db");
        if (!Files.exists(old)) return;
        Path backup = dir.resolve("users.db.v2-backup");
        if (Files.exists(backup)) backup = dir.resolve("users.db.v2-backup-" + System.currentTimeMillis());
        for (String suffix : List.of("-wal", "-shm")) {
            Path side = dir.resolve("users.db" + suffix);
            if (Files.exists(side)) Files.move(side, dir.resolve(backup.getFileName() + suffix));
        }
        Files.move(old, backup);
        log.warn("found a version 2 database, renamed to {}. Version 3 starts with empty data.", backup.getFileName());
    }

    /** A failed SQL statement, unchecked so that it can travel through a future. */
    public static final class DatabaseException extends RuntimeException {
        DatabaseException(SQLException cause) {
            super(cause.getMessage(), cause);
        }
    }
}
