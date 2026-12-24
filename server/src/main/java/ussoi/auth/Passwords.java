package ussoi.auth;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Salted PBKDF2 hashes, stored as "pbkdf2$iterations$salt$hash". Hashing is slow on purpose, so it and the decryption
 * run on their own small pool with a bounded queue; when that is full the caller gets a RejectedExecutionException in
 * the future. The server has one, shared by all logins.
 */
public final class Passwords implements AutoCloseable {
    /** For new hashes. A stored hash keeps its own number. */
    private static final int ITERATIONS = 210_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Hash of a random password that nobody knows, for {@link #verify} without an account. */
    private static final String NOBODY = hashNow(Tokens.random(16));

    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("crypto-", 0).daemon().factory());

    /** Hashes a password with a new salt, for storing. */
    public CompletableFuture<String> hash(String password) {
        return run(() -> hashNow(password));
    }

    /**
     * Checks a password against a stored hash. Pass null for an unknown account: it takes the same time as a wrong
     * password, so accounts cannot be guessed.
     */
    public CompletableFuture<Boolean> verify(String password, String storedOrNull) {
        return run(() -> verifyNow(password, storedOrNull == null ? NOBODY : storedOrNull) && storedOrNull != null);
    }

    /**
     * Runs other slow cryptography on the same pool.
     *
     * @return fails with a RejectedExecutionException when the queue is full
     */
    public <T> CompletableFuture<T> run(Supplier<T> work) {
        try {
            return CompletableFuture.supplyAsync(work, pool);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public void close() {
        pool.shutdown();
    }

    /** Like {@link #hash}, but on the calling thread. */
    static String hashNow(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return "pbkdf2$" + ITERATIONS + "$" + b64.encodeToString(salt) + "$"
                + b64.encodeToString(derive(password, salt, ITERATIONS));
    }

    /** Like {@link #verify}, but on the calling thread. {@code stored} must be a valid hash. */
    static boolean verifyNow(String password, String stored) {
        String[] parts = stored.split("\\$");
        byte[] salt = Base64.getDecoder().decode(parts[2]);
        byte[] expected = Base64.getDecoder().decode(parts[3]);
        return MessageDigest.isEqual(expected, derive(password, salt, Integer.parseInt(parts[1])));
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        } finally {
            spec.clearPassword();
        }
    }
}
