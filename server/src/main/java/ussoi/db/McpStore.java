package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Tokens;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The links that let AI agents use a phone, at most one for each phone. A link acts for the admin who made it: it ends
 * when that user is removed or gets a new password, like a tunnel token.
 */
public final class McpStore {
    private static final Logger log = LoggerFactory.getLogger(McpStore.class);
    /** The time of the last use is stored at most this often. */
    private static final long USED_EVERY_MS = 60_000;

    /**
     * @param token the secret part of the link, or "" if it cannot be read. Never log it
     * @param userId the admin who made it
     * @param canControl false for an agent that may only look
     * @param lastUsedAt in ms since 1970, 0 if never
     */
    public record Link(String deviceId, String deviceName, String token, String userId, boolean enabled,
                       boolean canControl, long lastUsedAt) {}

    private final Database db;
    private final SavedDataCipher cipher;

    public McpStore(Database db, SavedDataCipher cipher) {
        this.db = db;
        this.cipher = cipher;
    }

    /** All links, by the name of the phone. */
    public CompletableFuture<List<Link>> all() {
        return db.call(c -> Sql.list(c, rs -> {
            String deviceId = rs.getString("device_id");
            return new Link(deviceId, rs.getString("name"), read(deviceId, rs.getBytes("token")), rs.getString("user_id"),
                    rs.getBoolean("enabled"), rs.getBoolean("can_control"), rs.getLong("last_used_at"));
        }, "SELECT m.*,d.name FROM mcp_links m JOIN devices d USING(device_id) ORDER BY d.name,d.device_id"));
    }

    /** Makes a link that is on. False if the phone has one already or does not exist. */
    public CompletableFuture<Boolean> add(String deviceId, String userId, boolean canControl) {
        String token = Tokens.random(32);
        byte[] stored = cipher.seal(place(deviceId), token.getBytes(StandardCharsets.UTF_8));
        return db.call(c -> Sql.update(c, "INSERT OR IGNORE INTO mcp_links(device_id,token_hash,token,user_id,enabled,can_control)"
                        + " SELECT device_id,?,?,?,1,? FROM devices WHERE device_id=?",
                Tokens.hash(token), stored, userId, canControl, deviceId) == 1);
    }

    /** Changes what a link allows. The link itself stays the same. False if there is none. */
    public CompletableFuture<Boolean> update(String deviceId, boolean enabled, boolean canControl) {
        return db.call(c -> Sql.update(c, "UPDATE mcp_links SET enabled=?,can_control=? WHERE device_id=?",
                enabled, canControl, deviceId) == 1);
    }

    /** Ends a link for good. False if there is none. */
    public CompletableFuture<Boolean> remove(String deviceId) {
        return db.call(c -> Sql.update(c, "DELETE FROM mcp_links WHERE device_id=?", deviceId) == 1);
    }

    /** Finds the link that an agent used, and notes the time. Empty if it is unknown or switched off. */
    public CompletableFuture<Optional<Link>> use(String token) {
        String hash = Tokens.hash(token);
        long now = System.currentTimeMillis();
        return db.call(c -> {
            Optional<Link> found = Sql.one(c, rs -> new Link(rs.getString("device_id"), rs.getString("name"), token,
                    rs.getString("user_id"), true, rs.getBoolean("can_control"), rs.getLong("last_used_at")),
                    "SELECT m.*,d.name FROM mcp_links m JOIN devices d USING(device_id) WHERE m.token_hash=? AND m.enabled=1", hash);
            if (found.isPresent() && Math.abs(now - found.get().lastUsedAt) >= USED_EVERY_MS) {
                Sql.update(c, "UPDATE mcp_links SET last_used_at=? WHERE token_hash=?", now, hash);
            }
            return found;
        });
    }

    private String read(String deviceId, byte[] stored) {
        try {
            return new String(cipher.open(place(deviceId), stored), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            log.error("the MCP link of {} cannot be read. Was saved-data.key replaced?", deviceId);
            return "";
        }
    }

    private static String place(String deviceId) {
        return "mcp " + deviceId;
    }
}
