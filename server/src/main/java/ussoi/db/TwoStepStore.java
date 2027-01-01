package ussoi.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.GeneralSecurityException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Which users need a code from an authenticator app to log in, with its secret, encrypted. */
public final class TwoStepStore {
    private static final Logger log = LoggerFactory.getLogger(TwoStepStore.class);

    private final Database db;
    private final SavedDataCipher cipher;

    public TwoStepStore(Database db, SavedDataCipher cipher) {
        this.db = db;
        this.cipher = cipher;
    }

    /**
     * The secret of a user, empty if a password is enough. One that cannot be read comes back with no bytes, so that no
     * code fits it: a lost key must not open the login.
     */
    public CompletableFuture<Optional<byte[]>> secret(String userId) {
        return db.call(c -> Sql.one(c, rs -> Optional.ofNullable(rs.getBytes(1)),
                "SELECT two_step_secret FROM users WHERE user_id=?", userId).flatMap(found -> found).map(stored -> {
            try {
                return SavedDataCipher.isEncrypted(stored) ? cipher.open(place(userId), stored) : new byte[0];
            } catch (GeneralSecurityException e) {
                log.error("the two-step secret of {} cannot be read. Was saved-data.key replaced?", userId);
                return new byte[0];
            }
        }));
    }

    /** The ids of all users who need a code. */
    public CompletableFuture<Set<String>> users() {
        return db.call(c -> new HashSet<>(Sql.list(c, rs -> rs.getString(1),
                "SELECT user_id FROM users WHERE two_step_secret IS NOT NULL")));
    }

    /**
     * Switches it on and ends the other logins of the user, which needed only the password.
     *
     * @param step the time step of the code that was just used, see {@link #use}
     * @param keepTokenHash the login that stays
     */
    public CompletableFuture<Void> enable(String userId, byte[] secret, long step, String keepTokenHash) {
        byte[] stored = cipher.seal(place(userId), secret);
        return db.callAtomic(c -> {
            Sql.update(c, "UPDATE users SET two_step_secret=?, two_step_last=? WHERE user_id=?", stored, step, userId);
            Sql.update(c, "DELETE FROM sessions WHERE user_id=? AND token_hash<>?", userId, keepTokenHash);
            return null;
        });
    }

    /** Switches it off. False if there is no such user or it was off. */
    public CompletableFuture<Boolean> disable(String userId) {
        return db.call(c -> Sql.update(c, "UPDATE users SET two_step_secret=NULL, two_step_last=0"
                + " WHERE user_id=? AND two_step_secret IS NOT NULL", userId) == 1);
    }

    /** Uses up a code, so that somebody who saw it cannot use it again. False if it or a later one was used before. */
    public CompletableFuture<Boolean> use(String userId, long step) {
        return db.call(c -> Sql.update(c, "UPDATE users SET two_step_last=? WHERE user_id=? AND two_step_last<?",
                step, userId, step) == 1);
    }

    private static String place(String userId) {
        return "two-step " + userId;
    }
}
