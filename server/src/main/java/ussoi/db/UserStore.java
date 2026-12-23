package ussoi.db;

import ussoi.auth.Role;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Users and their login sessions. */
public final class UserStore {
    public record User(String userId, String name, Role role, long createdAt, String passwordHash) {}

    public record Session(String tokenHash, String userId, String name, Role role, long expiresAt) {}

    public enum Removal { REMOVED, NOT_FOUND, LAST_ADMIN }

    private final Database db;

    public UserStore(Database db) {
        this.db = db;
    }

    public CompletableFuture<Boolean> isEmpty() {
        return db.call(c -> Sql.one(c, rs -> 1, "SELECT 1 FROM users LIMIT 1").isEmpty());
    }

    public CompletableFuture<Optional<User>> find(String userId) {
        return db.call(c -> Sql.one(c, UserStore::user, "SELECT * FROM users WHERE user_id=?", userId));
    }

    public CompletableFuture<List<User>> list() {
        return db.call(c -> Sql.list(c, UserStore::user, "SELECT * FROM users ORDER BY user_id"));
    }

    /** False if the id is taken. */
    public CompletableFuture<Boolean> add(User u) {
        return db.call(c -> Sql.update(c, "INSERT OR IGNORE INTO users(user_id,name,password_hash,role,created_at)"
                + " VALUES(?,?,?,?,?)", u.userId, u.name, u.passwordHash, u.role.json(), u.createdAt) == 1);
    }

    public CompletableFuture<Removal> remove(String userId) {
        return db.call(c -> {
            Optional<User> user = Sql.one(c, UserStore::user, "SELECT * FROM users WHERE user_id=?", userId);
            if (user.isEmpty()) return Removal.NOT_FOUND;
            if (user.get().role == Role.ADMIN && adminCount(c) == 1) return Removal.LAST_ADMIN;
            Sql.update(c, "DELETE FROM users WHERE user_id=?", userId);
            return Removal.REMOVED;
        });
    }

    /** Also ends the user's tunnel tokens, and every session except the given one. False if there is no such user. */
    public CompletableFuture<Boolean> setPassword(String userId, String passwordHash, String keepTokenHash) {
        return db.call(c -> {
            Sql.update(c, "DELETE FROM sessions WHERE user_id=? AND token_hash<>?", userId, keepTokenHash);
            Sql.update(c, "DELETE FROM tunnel_tokens WHERE user_id=?", userId);
            return Sql.update(c, "UPDATE users SET password_hash=? WHERE user_id=?", passwordHash, userId) == 1;
        });
    }

    /**
     * False if the password changed or the user was removed while it was being checked.
     */
    public CompletableFuture<Boolean> addSession(User user, String tokenHash, long expiresAt) {
        return db.call(c -> {
            Sql.update(c, "DELETE FROM sessions WHERE expires_at<=?", System.currentTimeMillis());
            return Sql.update(c, "INSERT INTO sessions(token_hash,user_id,expires_at)"
                            + " SELECT ?,user_id,? FROM users WHERE user_id=? AND password_hash=?",
                    tokenHash, expiresAt, user.userId, user.passwordHash) == 1;
        });
    }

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
