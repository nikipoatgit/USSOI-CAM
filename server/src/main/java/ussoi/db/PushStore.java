package ussoi.db;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The browsers that get alerts while no page is open. Each belongs to the user who switched it on. */
public final class PushStore {
    /** More browsers of one user replace the oldest ones. */
    private static final int MAX_PER_USER = 20;

    /**
     * Where and how to reach one browser, as it said itself.
     *
     * @param endpoint a secret address at the push service. Never log it
     * @param publicKey and auth encrypt the messages, as base64url
     */
    public record Subscription(String endpoint, String publicKey, String auth) {}

    /** A browser to tell about a phone, with the name of that phone. */
    public record Target(Subscription subscription, String deviceName) {}

    private final Database db;

    public PushStore(Database db) {
        this.db = db;
    }

    /** Stores a browser. One that is known already belongs to this user from now on. */
    public CompletableFuture<Void> add(String userId, Subscription s) {
        return db.callAtomic(c -> {
            Sql.update(c, "INSERT OR REPLACE INTO push_subscriptions(endpoint,user_id,public_key,auth,created_at)"
                    + " VALUES(?,?,?,?,?)", s.endpoint, userId, s.publicKey, s.auth, System.currentTimeMillis());
            Sql.update(c, "DELETE FROM push_subscriptions WHERE user_id=? AND endpoint NOT IN (SELECT endpoint FROM"
                    + " push_subscriptions WHERE user_id=? ORDER BY created_at DESC LIMIT ?)", userId, userId, MAX_PER_USER);
            return null;
        });
    }

    /** Forgets a browser, whoever it belongs to. Only the browser and the push service know its endpoint. */
    public CompletableFuture<Integer> remove(String endpoint) {
        return db.call(c -> Sql.update(c, "DELETE FROM push_subscriptions WHERE endpoint=?", endpoint));
    }

    /** The browsers of all users who may see this phone now. */
    public CompletableFuture<List<Target>> forDevice(String deviceId) {
        return db.call(c -> Sql.list(c, rs -> new Target(new Subscription(rs.getString("endpoint"),
                        rs.getString("public_key"), rs.getString("auth")), rs.getString("name")),
                "SELECT p.endpoint,p.public_key,p.auth,d.name FROM push_subscriptions p JOIN devices d ON d.device_id=?"
                        + " WHERE" + DeviceStore.allowed("d", "p.user_id"), deviceId));
    }
}
