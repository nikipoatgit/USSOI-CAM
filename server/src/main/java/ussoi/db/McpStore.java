package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Tokens;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The links that let AI agents use phones: at most one for each phone, and one shared link for the phones that an admin
 * chose. A link acts for the admin who made it: it ends when that user is removed or gets a new password, like a tunnel
 * token.
 */
public final class McpStore {
    private static final Logger log = LoggerFactory.getLogger(McpStore.class);
    /** The time of the last use is stored at most this often. */
    private static final long USED_EVERY_MS = 60_000;
    /** Stands for the shared link where others have the id of their phone. No phone can have this id, which has a space. */
    private static final String SHARED = "shared link";

    /**
     * What a link allows. Without any of it an agent may only look at the state of the phone.
     *
     * @param control what an operator can do, such as recording
     * @param pictures take pictures with the cameras
     * @param files read the files, if the app allows it
     * @param shell run commands, if the app allows it
     */
    public record Rights(boolean control, boolean pictures, boolean files, boolean shell) {}

    /** A phone that a link reaches. */
    public record Phone(String deviceId, String name) {}

    /**
     * @param shared whether it is the link for several phones
     * @param phones what it reaches, by name: one, or for the shared link any number
     * @param token the secret part of the link, or "" if it cannot be read. Never log it
     * @param userId the admin who made it
     * @param rights what an agent may do beside looking at the state
     * @param lastUsedAt in ms since 1970, 0 if never
     */
    public record Link(boolean shared, List<Phone> phones, String token, String userId, boolean enabled,
                       Rights rights, long lastUsedAt) {}

    private final Database db;
    private final SavedDataCipher cipher;

    public McpStore(Database db, SavedDataCipher cipher) {
        this.db = db;
        this.cipher = cipher;
    }

    // ---- One phone ----

    /** The links of single phones, by the name of the phone. */
    public CompletableFuture<List<Link>> all() {
        return db.call(c -> Sql.list(c, rs -> ofPhone(rs, read(rs.getString("device_id"), rs.getBytes("token"))),
                "SELECT m.*,d.name FROM mcp_links m JOIN devices d USING(device_id) ORDER BY d.name,d.device_id"));
    }

    /** Makes a link that is on. False if the phone has one already or does not exist. */
    public CompletableFuture<Boolean> add(String deviceId, String userId, Rights rights) {
        String token = Tokens.random(32);
        return db.call(c -> Sql.update(c, "INSERT OR IGNORE INTO mcp_links(device_id,token_hash,token,user_id,enabled,can_control,pictures,files,shell)"
                        + " SELECT device_id,?,?,?,1,?,?,?,? FROM devices WHERE device_id=?",
                Tokens.hash(token), seal(deviceId, token), userId, rights.control, rights.pictures, rights.files,
                rights.shell, deviceId) == 1);
    }

    /** Changes what a link allows. The link itself stays the same. False if there is none. */
    public CompletableFuture<Boolean> update(String deviceId, boolean enabled, Rights rights) {
        return db.call(c -> Sql.update(c, "UPDATE mcp_links SET enabled=?,can_control=?,pictures=?,files=?,shell=? WHERE device_id=?",
                enabled, rights.control, rights.pictures, rights.files, rights.shell, deviceId) == 1);
    }

    /** Ends a link for good. False if there is none. */
    public CompletableFuture<Boolean> remove(String deviceId) {
        return db.call(c -> Sql.update(c, "DELETE FROM mcp_links WHERE device_id=?", deviceId) == 1);
    }

    // ---- Several phones ----

    /** The shared link, if there is one. */
    public CompletableFuture<Optional<Link>> shared() {
        return db.call(c -> Sql.one(c, rs -> ofSeveral(c, rs, read(SHARED, rs.getBytes("token"))), "SELECT * FROM mcp_shared"));
    }

    /** Makes the shared link. It is on. False if there is one already. Ids of phones that do not exist are left out. */
    public CompletableFuture<Boolean> addShared(List<String> deviceIds, String userId, Rights rights) {
        String token = Tokens.random(32);
        return db.callAtomic(c -> {
            if (Sql.update(c, "INSERT OR IGNORE INTO mcp_shared(id,token_hash,token,user_id,enabled,can_control,pictures,files,shell)"
                            + " VALUES(1,?,?,?,1,?,?,?,?)",
                    Tokens.hash(token), seal(SHARED, token), userId, rights.control, rights.pictures, rights.files, rights.shell) == 0) return false;
            setPhones(c, deviceIds);
            return true;
        });
    }

    /** Changes what the shared link allows and which phones it reaches. False if there is none. */
    public CompletableFuture<Boolean> updateShared(List<String> deviceIds, boolean enabled, Rights rights) {
        return db.callAtomic(c -> {
            if (Sql.update(c, "UPDATE mcp_shared SET enabled=?,can_control=?,pictures=?,files=?,shell=?", enabled,
                    rights.control, rights.pictures, rights.files, rights.shell) == 0) return false;
            setPhones(c, deviceIds);
            return true;
        });
    }

    /** Ends the shared link for good. False if there is none. */
    public CompletableFuture<Boolean> removeShared() {
        return db.call(c -> Sql.update(c, "DELETE FROM mcp_shared") == 1);
    }

    private static void setPhones(Connection c, List<String> deviceIds) throws SQLException {
        Sql.update(c, "DELETE FROM mcp_shared_devices");
        for (String id : deviceIds) {
            Sql.update(c, "INSERT OR IGNORE INTO mcp_shared_devices SELECT device_id FROM devices WHERE device_id=?", id);
        }
    }

    // ---- Both ----

    /** Finds the link that an agent used, and notes the time. Empty if it is unknown or switched off. */
    public CompletableFuture<Optional<Link>> use(String token) {
        String hash = Tokens.hash(token);
        return db.call(c -> {
            Optional<Link> one = Sql.one(c, rs -> ofPhone(rs, token),
                    "SELECT m.*,d.name FROM mcp_links m JOIN devices d USING(device_id) WHERE m.token_hash=? AND m.enabled=1", hash);
            if (one.isPresent()) {
                noteUse(c, "mcp_links", hash, one.get());
                return one;
            }
            Optional<Link> several = Sql.one(c, rs -> ofSeveral(c, rs, token),
                    "SELECT * FROM mcp_shared WHERE token_hash=? AND enabled=1", hash);
            if (several.isPresent()) noteUse(c, "mcp_shared", hash, several.get());
            return several;
        });
    }

    private static void noteUse(Connection c, String table, String hash, Link link) throws SQLException {
        long now = System.currentTimeMillis();
        if (Math.abs(now - link.lastUsedAt) < USED_EVERY_MS) return;
        Sql.update(c, "UPDATE " + table + " SET last_used_at=? WHERE token_hash=?", now, hash);
    }

    private static Link ofPhone(ResultSet rs, String token) throws SQLException {
        return link(rs, false, List.of(new Phone(rs.getString("device_id"), rs.getString("name"))), token);
    }

    private static Link ofSeveral(Connection c, ResultSet rs, String token) throws SQLException {
        List<Phone> phones = Sql.list(c, row -> new Phone(row.getString(1), row.getString(2)),
                "SELECT device_id,name FROM mcp_shared_devices JOIN devices USING(device_id) ORDER BY name,device_id");
        return link(rs, true, new ArrayList<>(phones), token);
    }

    private static Link link(ResultSet rs, boolean shared, List<Phone> phones, String token) throws SQLException {
        return new Link(shared, phones, token, rs.getString("user_id"), rs.getBoolean("enabled"),
                new Rights(rs.getBoolean("can_control"), rs.getBoolean("pictures"), rs.getBoolean("files"), rs.getBoolean("shell")), rs.getLong("last_used_at"));
    }

    /** @param owner the id of the phone, or {@link #SHARED} */
    private byte[] seal(String owner, String token) {
        return cipher.seal("mcp " + owner, token.getBytes(StandardCharsets.UTF_8));
    }

    private String read(String owner, byte[] stored) {
        try {
            return new String(cipher.open("mcp " + owner, stored), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            log.error("the MCP link of {} cannot be read. Was saved-data.key replaced?", owner);
            return "";
        }
    }
}
