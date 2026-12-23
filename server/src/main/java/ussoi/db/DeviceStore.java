package ussoi.db;

import ussoi.auth.Tokens;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Rooms, the phones in them, and the serial tunnels of each phone. */
public final class DeviceStore {
    /** roomKey is random and says which room it is. roomId is what people type on the phone. Both are unique, and so is name. */
    public record Room(String roomKey, String roomId, String name, String passwordHash) {}

    public record Device(String deviceId, String roomKey, String name, long lastSeenAt, byte[] hello, byte[] state) {}

    public record TunnelRow(String deviceId, String tunnelId, String name) {}

    /** A user's own token for a tunnel. It works until that user is removed or gets a new password. */
    public record TunnelAccess(TunnelRow tunnel, String userId, String token) {}

    public enum Enrollment { DONE, ROOM_GONE, IN_OTHER_ROOM }

    private static final String ACCESS = "SELECT * FROM tunnel_tokens JOIN tunnels USING(device_id,tunnel_id)";
    private static final int MAX_TUNNELS_PER_DEVICE = 64;

    /** True for a row with a room_key that the user may enter. Asked each time, so that a change counts at once. */
    private static String allowed(String table, String userId) {
        return " EXISTS (SELECT 1 FROM users a WHERE a.user_id=" + userId + " AND (a.role='admin' OR a.all_rooms=1 OR EXISTS"
                + " (SELECT 1 FROM user_rooms ar WHERE ar.user_id=a.user_id AND ar.room_key=" + table + ".room_key)))";
    }

    private final Database db;

    public DeviceStore(Database db) {
        this.db = db;
    }

    // ---- Rooms ----

    public CompletableFuture<List<Room>> rooms() {
        return db.call(c -> Sql.list(c, DeviceStore::room, "SELECT * FROM rooms ORDER BY name COLLATE NOCASE"));
    }

    public CompletableFuture<List<Room>> roomsOf(String userId) {
        return db.call(c -> Sql.list(c, DeviceStore::room,
                "SELECT * FROM rooms WHERE" + allowed("rooms", "?") + " ORDER BY name COLLATE NOCASE", userId));
    }

    public CompletableFuture<Optional<Room>> room(String roomId) {
        return db.call(c -> Sql.one(c, DeviceStore::room, "SELECT * FROM rooms WHERE room_id=?", roomId));
    }

    /** The user who adds a room may enter it. False if the id or the name is taken. */
    public CompletableFuture<Boolean> addRoom(String roomId, String name, String passwordHash, String userId) {
        return db.callAtomic(c -> {
            String key = Tokens.random(16);
            if (Sql.update(c, "INSERT OR IGNORE INTO rooms(room_key,room_id,name,password_hash) VALUES(?,?,?,?)",
                    key, roomId, name, passwordHash) == 0) return false;
            Sql.update(c, "INSERT INTO user_rooms(user_id,room_key) SELECT user_id,? FROM users WHERE user_id=? AND all_rooms=0",
                    key, userId);
            return true;
        });
    }

    /** Removes the room with its devices and returns their ids. Empty if the user knows no such room. */
    public CompletableFuture<Optional<List<String>>> removeRoom(String roomKey, String userId) {
        return db.call(c -> {
            List<String> devices = Sql.list(c, rs -> rs.getString(1),
                    "SELECT device_id FROM devices WHERE room_key=?", roomKey);
            return Sql.update(c, "DELETE FROM rooms WHERE room_key=? AND" + allowed("rooms", "?"), roomKey, userId) == 1
                    ? Optional.of(devices) : Optional.empty();
        });
    }

    // ---- Devices ----

    public CompletableFuture<List<Device>> devices() {
        return db.call(c -> Sql.list(c, DeviceStore::device, "SELECT * FROM devices ORDER BY name, device_id"));
    }

    /** Empty if there is no such device in a room that the user may enter. */
    public CompletableFuture<Optional<Device>> deviceOf(String userId, String deviceId) {
        return db.call(c -> Sql.one(c, DeviceStore::device,
                "SELECT * FROM devices WHERE device_id=? AND" + allowed("devices", "?"), deviceId, userId));
    }

    public CompletableFuture<Optional<Device>> deviceByToken(String tokenHash) {
        return db.call(c -> Sql.one(c, DeviceStore::device, "SELECT * FROM devices WHERE token_hash=?", tokenHash));
    }

    /**
     * Creates the device or gives the known one a new token.
     * The password of one room must not be enough to take over a device of another one.
     */
    public CompletableFuture<Enrollment> enroll(String deviceId, String roomKey, String name, String tokenHash) {
        return db.call(c -> {
            int stored = Sql.update(c, "INSERT INTO devices(device_id,room_key,name,token_hash,last_seen_at)"
                            + " SELECT ?,room_key,?,?,? FROM rooms WHERE room_key=?"
                            + " ON CONFLICT(device_id) DO UPDATE SET name=excluded.name,"
                            + " token_hash=excluded.token_hash, last_seen_at=excluded.last_seen_at"
                            + " WHERE room_key=excluded.room_key",
                    deviceId, name, tokenHash, System.currentTimeMillis(), roomKey);
            if (stored == 1) return Enrollment.DONE;
            return Sql.one(c, rs -> 1, "SELECT 1 FROM rooms WHERE room_key=?", roomKey).isEmpty()
                    ? Enrollment.ROOM_GONE : Enrollment.IN_OTHER_ROOM;
        });
    }

    public CompletableFuture<Boolean> removeDevice(String deviceId) {
        return db.call(c -> Sql.update(c, "DELETE FROM devices WHERE device_id=?", deviceId) == 1);
    }

    public CompletableFuture<Void> saveSeen(String deviceId, byte[] hello, byte[] state) {
        return db.call(c -> {
            Sql.update(c, "UPDATE devices SET last_seen_at=?, last_hello=?, last_state=? WHERE device_id=?",
                    System.currentTimeMillis(), hello, state, deviceId);
            return null;
        });
    }

    // ---- Tunnels ----

    /** Finds the tunnel or creates it. Empty if the device is gone or has too many. */
    public CompletableFuture<Optional<TunnelRow>> ensureTunnel(String deviceId, String tunnelId) {
        return db.call(c -> {
            Sql.update(c, "INSERT OR IGNORE INTO tunnels(device_id,tunnel_id,name)"
                            + " SELECT device_id,?,? FROM devices WHERE device_id=?"
                            + " AND (SELECT count(*) FROM tunnels WHERE device_id=?)<?",
                    tunnelId, tunnelId, deviceId, deviceId, MAX_TUNNELS_PER_DEVICE);
            return Sql.one(c, DeviceStore::tunnel, "SELECT * FROM tunnels WHERE device_id=? AND tunnel_id=?",
                    deviceId, tunnelId);
        });
    }

    public CompletableFuture<Void> renameTunnel(String deviceId, String tunnelId, String name) {
        return db.call(c -> {
            Sql.update(c, "UPDATE tunnels SET name=? WHERE device_id=? AND tunnel_id=?", name, deviceId, tunnelId);
            return null;
        });
    }

    /** The device's tunnels with the tokens of the user behind this login. Empty if the login has just ended. */
    public CompletableFuture<List<TunnelAccess>> tunnels(String deviceId, String sessionTokenHash) {
        return db.call(c -> {
            for (TunnelRow row : Sql.list(c, DeviceStore::tunnel, "SELECT * FROM tunnels WHERE device_id=?", deviceId)) {
                Sql.update(c, "INSERT OR IGNORE INTO tunnel_tokens(token,device_id,tunnel_id,user_id)"
                                + " SELECT ?,?,?,user_id FROM sessions WHERE token_hash=?",
                        Tokens.random(24), deviceId, row.tunnelId, sessionTokenHash);
            }
            return Sql.list(c, DeviceStore::access, ACCESS + " JOIN sessions s USING(user_id)"
                    + " WHERE device_id=? AND s.token_hash=? ORDER BY tunnel_id", deviceId, sessionTokenHash);
        });
    }

    public CompletableFuture<Optional<TunnelAccess>> tunnelByToken(String token) {
        return db.call(c -> Sql.one(c, DeviceStore::access,
                ACCESS + " JOIN devices USING(device_id) WHERE token=? AND" + allowed("devices", "tunnel_tokens.user_id"), token));
    }

    private static Room room(ResultSet rs) throws SQLException {
        return new Room(rs.getString("room_key"), rs.getString("room_id"), rs.getString("name"), rs.getString("password_hash"));
    }

    private static Device device(ResultSet rs) throws SQLException {
        return new Device(rs.getString("device_id"), rs.getString("room_key"), rs.getString("name"),
                rs.getLong("last_seen_at"), rs.getBytes("last_hello"), rs.getBytes("last_state"));
    }

    private static TunnelRow tunnel(ResultSet rs) throws SQLException {
        return new TunnelRow(rs.getString("device_id"), rs.getString("tunnel_id"), rs.getString("name"));
    }

    private static TunnelAccess access(ResultSet rs) throws SQLException {
        return new TunnelAccess(tunnel(rs), rs.getString("user_id"), rs.getString("token"));
    }
}
