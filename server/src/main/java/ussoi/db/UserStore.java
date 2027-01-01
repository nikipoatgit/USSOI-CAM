package ussoi.db;

import ussoi.auth.Role;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Users and their login sessions. Of session tokens only the hashes are stored.
 * It does not end open connections: the caller does that with {@code LoginSocketRegistry} and {@code TunnelRegistry}.
 */
public final class UserStore {
    /** A user. createdAt is in ms since 1970. */
    public record User(String userId, String name, Role role, long createdAt, String passwordHash) {}

    /**
     * Which rooms a user may enter. Admins may enter all, whatever is stored.
     *
     * @param keys the room keys, not the IDs that people type; empty if all is true
     */
    public record Rooms(boolean all, List<String> keys) {
        public static final Rooms ALL = new Rooms(true, List.of());
    }

    /**
     * A login that is still valid, with the user as stored at the time it was looked up. expiresAt is in ms since 1970.
     */
    public record Session(String tokenHash, String userId, String name, Role role, long expiresAt) {}

    /** What became of removing a user. The last admin stays, else nobody could manage the server. */
    public enum Removal { REMOVED, NOT_FOUND, LAST_ADMIN }

    private final Database db;

    public UserStore(Database db) {
        this.db = db;
    }

    /** True if there is no user at all. */
    public CompletableFuture<Boolean> isEmpty() {
        return db.call(c -> Sql.one(c, rs -> 1, "SELECT 1 FROM users LIMIT 1").isEmpty());
    }

    public CompletableFuture<Optional<User>> find(String userId) {
        return db.call(c -> Sql.one(c, UserStore::user, "SELECT * FROM users WHERE user_id=?", userId));
    }

    public CompletableFuture<List<User>> list() {
        return db.call(c -> Sql.list(c, UserStore::user, "SELECT * FROM users ORDER BY user_id"));
    }

    /**
     * Adds a user with the rooms they may enter.
     *
     * @return false if the id is taken
     */
    public CompletableFuture<Boolean> add(User u, Rooms rooms) {
        return db.callAtomic(c -> {
            if (Sql.update(c, "INSERT OR IGNORE INTO users(user_id,name,password_hash,role,created_at,all_rooms)"
                    + " VALUES(?,?,?,?,?,0)", u.userId, u.name, u.passwordHash, u.role.json(), u.createdAt) == 0) return false;
            storeRooms(c, u.userId, rooms);
            return true;
        });
    }

    /**
     * Replaces the rooms a user may enter.
     *
     * @return false if there is no such user
     */
    public CompletableFuture<Boolean> setRooms(String userId, Rooms rooms) {
        return db.callAtomic(c -> storeRooms(c, userId, rooms));
    }

    /**
     * Gives the rooms of each user that may not enter all.
     *
     * @return user id to room keys; a user who may enter all is not in it
     */
    public CompletableFuture<Map<String, List<String>>> selectedRooms() {
        return db.call(c -> {
            Map<String, List<String>> result = new HashMap<>();
            Sql.list(c, rs -> result.put(rs.getString(1), new ArrayList<>()), "SELECT user_id FROM users WHERE all_rooms=0");
            Sql.list(c, rs -> result.get(rs.getString(1)).add(rs.getString(2)),
                    "SELECT user_id,room_key FROM user_rooms JOIN users USING(user_id) WHERE all_rooms=0");
            return result;
        });
    }

    /**
     * Stores the rooms of a user. Rooms that are gone meanwhile are left out.
     *
     * @return false if there is no such user
     */
    private static boolean storeRooms(Connection c, String userId, Rooms rooms) throws SQLException {
        if (Sql.update(c, "UPDATE users SET all_rooms=? WHERE user_id=?", rooms.all, userId) == 0) return false;
        Sql.update(c, "DELETE FROM user_rooms WHERE user_id=?", userId);
        for (String key : rooms.keys) {
            Sql.update(c, "INSERT OR IGNORE INTO user_rooms(user_id,room_key) SELECT ?,room_key FROM rooms WHERE room_key=?", userId, key);
        }
        return true;
    }

    /** Removes a user with their sessions and tunnel tokens, except the last admin. */
    public CompletableFuture<Removal> remove(String userId) {
        return db.call(c -> {
            Optional<User> user = Sql.one(c, UserStore::user, "SELECT * FROM users WHERE user_id=?", userId);
            if (user.isEmpty()) return Removal.NOT_FOUND;
            if (user.get().role == Role.ADMIN && adminCount(c) == 1) return Removal.LAST_ADMIN;
            Sql.update(c, "DELETE FROM users WHERE user_id=?", userId);
            return Removal.REMOVED;
        });
    }

    /**
     * Changes the password. Also ends the user's tunnel tokens, alerts and MCP links, and every session except the given one.
     *
     * @param keepTokenHash the hash of the session that stays, usually that of the caller
     * @return false if there is no such user
     */
    public CompletableFuture<Boolean> setPassword(String userId, String passwordHash, String keepTokenHash) {
        return db.call(c -> {
            Sql.update(c, "DELETE FROM sessions WHERE user_id=? AND token_hash<>?", userId, keepTokenHash);
            Sql.update(c, "DELETE FROM tunnel_tokens WHERE user_id=?", userId);
            Sql.update(c, "DELETE FROM push_subscriptions WHERE user_id=?", userId);
            Sql.update(c, "DELETE FROM mcp_links WHERE user_id=?", userId);
            Sql.update(c, "DELETE FROM mcp_shared WHERE user_id=?", userId);
            return Sql.update(c, "UPDATE users SET password_hash=? WHERE user_id=?", passwordHash, userId) == 1;
        });
    }

    /**
     * Stores a login and removes the expired ones of all users.
     *
     * @param user as it was when the password was checked
     * @param expiresAt in ms since 1970
     * @return false if the password changed or the user was removed while it was being checked
     */
    public CompletableFuture<Boolean> addSession(User user, String tokenHash, long expiresAt) {
        return db.call(c -> {
            Sql.update(c, "DELETE FROM sessions WHERE expires_at<=?", System.currentTimeMillis());
            return Sql.update(c, "INSERT INTO sessions(token_hash,user_id,expires_at)"
                            + " SELECT ?,user_id,? FROM users WHERE user_id=? AND password_hash=?",
                    tokenHash, expiresAt, user.userId, user.passwordHash) == 1;
        });
    }

    /** Finds a login by the hash of its token. Empty if it has ended or expired. */
    public CompletableFuture<Optional<Session>> findSession(String tokenHash) {
        return db.call(c -> Sql.one(c, rs -> new Session(rs.getString("token_hash"), rs.getString("user_id"),
                        rs.getString("name"), Role.parse(rs.getString("role")).orElseThrow(), rs.getLong("expires_at")),
                "SELECT s.token_hash,s.expires_at,u.user_id,u.name,u.role FROM sessions s JOIN users u USING(user_id)"
                        + " WHERE s.token_hash=? AND s.expires_at>?", tokenHash, System.currentTimeMillis()));
    }

    public CompletableFuture<Void> removeSession(String tokenHash) {
        return db.call(c -> {
            Sql.update(c, "DELETE FROM sessions WHERE token_hash=?", tokenHash);
            return null;
        });
    }

    private static int adminCount(Connection c) throws SQLException {
        return Sql.one(c, rs -> rs.getInt(1), "SELECT count(*) FROM users WHERE role=?", Role.ADMIN.json()).orElse(0);
    }

    private static User user(ResultSet rs) throws SQLException {
        return new User(rs.getString("user_id"), rs.getString("name"), Role.parse(rs.getString("role")).orElseThrow(),
                rs.getLong("created_at"), rs.getString("password_hash"));
    }
}
