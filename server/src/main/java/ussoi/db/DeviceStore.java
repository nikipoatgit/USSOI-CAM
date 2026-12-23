package ussoi.db;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Rooms, the phones in them, and the serial tunnels of each phone. */
public final class DeviceStore {
    public record Room(String roomId, String name, String passwordHash) {}

    public record Device(String deviceId, String roomId, String name, long lastSeenAt, byte[] hello, byte[] state) {}

    public record TunnelRow(String deviceId, String tunnelId, String name, String token) {}

    private static final int MAX_TUNNELS_PER_DEVICE = 64;

    private final Database db;

    public DeviceStore(Database db) {
        this.db = db;
    }

    // ---- Rooms ----

    public CompletableFuture<List<Room>> rooms() {
        return db.call(c -> Sql.list(c, DeviceStore::room, "SELECT * FROM rooms ORDER BY name, room_id"));
    }

    public CompletableFuture<Optional<Room>> room(String roomId) {
        return db.call(c -> Sql.one(c, DeviceStore::room, "SELECT * FROM rooms WHERE room_id=?", roomId));
    }

    /** False if the id is taken. */
    public CompletableFuture<Boolean> addRoom(Room r) {
        return db.call(c -> Sql.update(c, "INSERT OR IGNORE INTO rooms(room_id,name,password_hash) VALUES(?,?,?)",
                r.roomId, r.name, r.passwordHash) == 1);
    }

    /** Removes the room with its devices and returns their ids. Empty if there is no such room. */
    public CompletableFuture<Optional<List<String>>> removeRoom(String roomId) {
        return db.call(c -> {
            List<String> devices = Sql.list(c, rs -> rs.getString(1),
                    "SELECT device_id FROM devices WHERE room_id=?", roomId);
            return Sql.update(c, "DELETE FROM rooms WHERE room_id=?", roomId) == 1
                    ? Optional.of(devices) : Optional.empty();
        });
    }

    // ---- Devices ----

    public CompletableFuture<List<Device>> devices() {
        return db.call(c -> Sql.list(c, DeviceStore::device, "SELECT * FROM devices ORDER BY name, device_id"));
    }

    public CompletableFuture<Optional<Device>> device(String deviceId) {
        return db.call(c -> Sql.one(c, DeviceStore::device, "SELECT * FROM devices WHERE device_id=?", deviceId));
    }

    public CompletableFuture<Optional<Device>> deviceByToken(String tokenHash) {
        return db.call(c -> Sql.one(c, DeviceStore::device, "SELECT * FROM devices WHERE token_hash=?", tokenHash));
    }

    /**
     * Creates the device or gives the known one a new token.
     * False if the room was removed while the password was being checked.
     */
    public CompletableFuture<Boolean> enroll(String deviceId, String roomId, String name, String tokenHash) {
        return db.call(c -> Sql.update(c, "INSERT INTO devices(device_id,room_id,name,token_hash,last_seen_at)"
                        + " SELECT ?,room_id,?,?,? FROM rooms WHERE room_id=?"
                        + " ON CONFLICT(device_id) DO UPDATE SET room_id=excluded.room_id, name=excluded.name,"
                        + " token_hash=excluded.token_hash, last_seen_at=excluded.last_seen_at",
                deviceId, name, tokenHash, System.currentTimeMillis(), roomId) == 1);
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

    /** Finds the tunnel or creates it with the given token. Empty if the device is gone or has too many. */
    public CompletableFuture<Optional<TunnelRow>> ensureTunnel(String deviceId, String tunnelId, String newToken) {
        return db.call(c -> {
            Sql.update(c, "INSERT OR IGNORE INTO tunnels(device_id,tunnel_id,name,token)"
                            + " SELECT device_id,?,?,? FROM devices WHERE device_id=?"
                            + " AND (SELECT count(*) FROM tunnels WHERE device_id=?)<?",
                    tunnelId, tunnelId, newToken, deviceId, deviceId, MAX_TUNNELS_PER_DEVICE);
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

    public CompletableFuture<List<TunnelRow>> tunnels(String deviceId) {
        return db.call(c -> Sql.list(c, DeviceStore::tunnel,
                "SELECT * FROM tunnels WHERE device_id=? ORDER BY tunnel_id", deviceId));
    }

    public CompletableFuture<Optional<TunnelRow>> tunnelByToken(String token) {
        return db.call(c -> Sql.one(c, DeviceStore::tunnel, "SELECT * FROM tunnels WHERE token=?", token));
    }

    private static Room room(ResultSet rs) throws SQLException {
        return new Room(rs.getString("room_id"), rs.getString("name"), rs.getString("password_hash"));
    }

    private static Device device(ResultSet rs) throws SQLException {
        return new Device(rs.getString("device_id"), rs.getString("room_id"), rs.getString("name"),
                rs.getLong("last_seen_at"), rs.getBytes("last_hello"), rs.getBytes("last_state"));
    }

    private static TunnelRow tunnel(ResultSet rs) throws SQLException {
        return new TunnelRow(rs.getString("device_id"), rs.getString("tunnel_id"), rs.getString("name"),
                rs.getString("token"));
    }
}
