package ussoi.db;

import ussoi.auth.Tokens;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Rooms, the phones in them, and the serial tunnels of each phone.
 * It holds what is stored, not what is live: open connections are in {@code ussoi.device.DeviceRegistry} and
 * {@code ussoi.tunnel.TunnelRegistry}. All futures come from {@link Database}.
 */
public final class DeviceStore {
    /**
     * A room. roomKey is random and says which room it is. roomId is what people type on the phone. Both are unique,
     * and so is name.
     */
    public record Room(String roomKey, String roomId, String name, String passwordHash) {}

    /**
     * A phone as it was last stored.
     *
     * @param lastSeenAt in ms since 1970, by the clock of the server
     * @param hello the last {@code DeviceHello} as protobuf, or {@code null}
     * @param state the last {@code DeviceState} as protobuf, or {@code null}
     */
    public record Device(String deviceId, String roomKey, String name, long lastSeenAt, byte[] hello, byte[] state) {}

    /** A serial tunnel. The phone chooses tunnelId, which is unique only within that phone. */
    public record TunnelRow(String deviceId, String tunnelId, String name) {}

    /**
     * A user's own token for a tunnel. It works until that user is removed or gets a new password, or the phone is
     * removed.
     */
    public record TunnelAccess(TunnelRow tunnel, String userId, String token) {}

    /**
     * The TCP and UDP port of a tunnel.
     *
     * @param number stays the same while the port is closed
     * @param openTo a word of {@code ussoi.tunnel.ToolPorts.OpenTo}
     */
    public record TunnelPort(TunnelRow tunnel, int number, String openTo) {}

    /** What became of a phone login: stored, the room was removed meanwhile, or the phone belongs to another room. */
    public enum Enrollment { DONE, ROOM_GONE, IN_OTHER_ROOM }

    private static final String ACCESS = "SELECT * FROM tunnel_tokens JOIN tunnels USING(device_id,tunnel_id)";
    private static final int MAX_TUNNELS_PER_DEVICE = 64;

    /**
     * Gives an SQL condition that is true for a row with a room_key that the user may enter. It is asked each time, so
     * that a change counts at once.
     *
     * @param table the table or alias with the room_key
     * @param userId an SQL expression, such as {@code ?} or a column, never the id itself
     */
    private static String allowed(String table, String userId) {
        return " EXISTS (SELECT 1 FROM users a WHERE a.user_id=" + userId + " AND (a.role='admin' OR a.all_rooms=1 OR EXISTS"
                + " (SELECT 1 FROM user_rooms ar WHERE ar.user_id=a.user_id AND ar.room_key=" + table + ".room_key)))";
    }

    private final Database db;

    public DeviceStore(Database db) {
        this.db = db;
    }

    // ---- Rooms ----

    /** Gives all rooms by name, whoever may enter them. */
    public CompletableFuture<List<Room>> rooms() {
        return db.call(c -> Sql.list(c, DeviceStore::room, "SELECT * FROM rooms ORDER BY name COLLATE NOCASE"));
    }

    /** Gives the rooms that the user may enter, by name. */
    public CompletableFuture<List<Room>> roomsOf(String userId) {
        return db.call(c -> Sql.list(c, DeviceStore::room,
                "SELECT * FROM rooms WHERE" + allowed("rooms", "?") + " ORDER BY name COLLATE NOCASE", userId));
    }

    /** Finds a room by the ID that people type, not by its key. */
    public CompletableFuture<Optional<Room>> room(String roomId) {
        return db.call(c -> Sql.one(c, DeviceStore::room, "SELECT * FROM rooms WHERE room_id=?", roomId));
    }

    /**
     * Adds a room under a new random key.
     *
     * @return false if the id or the name is taken
     */
    public CompletableFuture<Boolean> addRoom(String roomId, String name, String passwordHash) {
        return db.call(c -> Sql.update(c, "INSERT OR IGNORE INTO rooms(room_key,room_id,name,password_hash) VALUES(?,?,?,?)",
                Tokens.random(16), roomId, name, passwordHash) == 1);
    }

    /**
     * Removes the room with its devices and returns their ids, so that the caller can end their connections.
     *
     * @return empty if there is no such room
     */
    public CompletableFuture<Optional<List<String>>> removeRoom(String roomKey) {
        return db.call(c -> {
            List<String> devices = Sql.list(c, rs -> rs.getString(1),
                    "SELECT device_id FROM devices WHERE room_key=?", roomKey);
            return Sql.update(c, "DELETE FROM rooms WHERE room_key=?", roomKey) == 1
                    ? Optional.of(devices) : Optional.empty();
        });
    }

    // ---- Devices ----

    /** Gives the phones of all rooms. The caller must check which of them a user may see. */
    public CompletableFuture<List<Device>> devices() {
        return db.call(c -> Sql.list(c, DeviceStore::device, "SELECT * FROM devices ORDER BY name, device_id"));
    }

    /**
     * Finds a phone for a user. Everything a user does with a phone must get it from here.
     *
     * @return empty if there is no such device in a room that the user may enter
     */
    public CompletableFuture<Optional<Device>> deviceOf(String userId, String deviceId) {
        return db.call(c -> Sql.one(c, DeviceStore::device,
                "SELECT * FROM devices WHERE device_id=? AND" + allowed("devices", "?"), deviceId, userId));
    }

    /**
     * Finds the phone that logged in with this token.
     *
     * @param tokenHash the hash of the token, the only form that is stored
     */
    public CompletableFuture<Optional<Device>> deviceByToken(String tokenHash) {
        return db.call(c -> Sql.one(c, DeviceStore::device, "SELECT * FROM devices WHERE token_hash=?", tokenHash));
    }

    /**
     * Finds entries of phones whose app was installed again since. This is a hint for admins, from the Android ID.
     *
     * @return device id of the old entry to that of the newest entry of the same phone
     */
    public CompletableFuture<Map<String, String>> replacedDevices() {
        return db.call(c -> Sql.list(c, rs -> Map.entry(rs.getString(1), rs.getString(2)), """
                SELECT d.device_id, (SELECT o.device_id FROM devices o JOIN device_numbers m USING(device_id)
                    WHERE o.android_id=d.android_id ORDER BY m.nr DESC LIMIT 1) AS newest
                FROM devices d WHERE d.android_id IS NOT NULL AND newest<>d.device_id""")
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
    }

    /**
     * Creates the device or gives the known one a new token. The password of one room must not be enough to take over a
     * device of another one.
     * A new device also gets the number that stands for it in the large tables. It keeps it until it is removed, and no
     * other device ever gets the same.
     *
     * @param androidId only a hint for people, may be {@code null}: it never says which device this is, because anyone
     *     can send any
     */
    public CompletableFuture<Enrollment> enroll(String deviceId, String roomKey, String name, String tokenHash,
                                                String androidId) {
        return db.callAtomic(c -> {
            int stored = Sql.update(c, "INSERT INTO devices(device_id,room_key,name,token_hash,last_seen_at,android_id)"
                            + " SELECT ?,room_key,?,?,?,? FROM rooms WHERE room_key=?"
                            + " ON CONFLICT(device_id) DO UPDATE SET name=excluded.name,"
                            + " token_hash=excluded.token_hash, last_seen_at=excluded.last_seen_at,"
                            + " android_id=coalesce(excluded.android_id,android_id)"
                            + " WHERE room_key=excluded.room_key",
                    deviceId, name, tokenHash, System.currentTimeMillis(), androidId, roomKey);
            if (stored == 1) {
                Sql.update(c, "INSERT OR IGNORE INTO device_numbers(device_id) VALUES(?)", deviceId);
                return Enrollment.DONE;
            }
            return Sql.one(c, rs -> 1, "SELECT 1 FROM rooms WHERE room_key=?", roomKey).isEmpty()
                    ? Enrollment.ROOM_GONE : Enrollment.IN_OTHER_ROOM;
        });
    }

    /**
     * Removes a phone with its tunnels, telemetry and saved data. The caller ends its connections.
     *
     * @return false if there is no such phone
     */
    public CompletableFuture<Boolean> removeDevice(String deviceId) {
        return db.call(c -> Sql.update(c, "DELETE FROM devices WHERE device_id=?", deviceId) == 1);
    }

    /**
     * Stores the last messages of a phone, so that browsers can show it while it is offline. The time is taken from the
     * clock of the server.
     *
     * @param hello the {@code DeviceHello} as protobuf, may be {@code null}
     * @param state the {@code DeviceState} as protobuf, may be {@code null}
     */
    public CompletableFuture<Void> saveSeen(String deviceId, byte[] hello, byte[] state) {
        return db.call(c -> {
            Sql.update(c, "UPDATE devices SET last_seen_at=?, last_hello=?, last_state=? WHERE device_id=?",
                    System.currentTimeMillis(), hello, state, deviceId);
            return null;
        });
    }

    // ---- Tunnels ----

    /**
     * Finds the tunnel or creates it, named after its id at first.
     *
     * @return empty if the device is gone or has too many tunnels
     */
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

    /**
     * Gives the device's tunnels with the tokens of the user behind this login. Missing tokens are created.
     * It does not check whether the user may enter the room of the phone, see {@link #deviceOf}.
     *
     * @return empty if the login has just ended
     */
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

    /**
     * Finds the tunnel that a serial tool wants to open.
     *
     * @return empty if the token is unknown or its user may not enter the room of the phone any more
     */
    public CompletableFuture<Optional<TunnelAccess>> tunnelByToken(String token) {
        return db.call(c -> Sql.one(c, DeviceStore::access,
                ACCESS + " JOIN devices USING(device_id) WHERE token=? AND" + allowed("devices", "tunnel_tokens.user_id"), token));
    }

    /** Gives the ports of all tunnels that ever had one, also the closed ones. */
    public CompletableFuture<List<TunnelPort>> tunnelPorts() {
        return db.call(c -> Sql.list(c, rs -> new TunnelPort(tunnel(rs), rs.getInt("port"), rs.getString("port_open_to")),
                "SELECT * FROM tunnels WHERE port IS NOT NULL ORDER BY port"));
    }

    /**
     * Stores the port of a tunnel. No two tunnels may have the same number.
     *
     * @return false if the tunnel is gone
     */
    public CompletableFuture<Boolean> savePort(TunnelPort port) {
        return db.call(c -> Sql.update(c, "UPDATE tunnels SET port=?, port_open_to=? WHERE device_id=? AND tunnel_id=?",
                port.number(), port.openTo(), port.tunnel().deviceId(), port.tunnel().tunnelId()) == 1);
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
