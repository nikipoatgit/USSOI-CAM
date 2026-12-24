package ussoi.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Makes and hashes the random tokens for logins, phones and tunnels, and other ids that nobody may guess. */
public final class Tokens {
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * A random value from a secure source.
     *
     * @param bytes how many random bytes; the text is about a third longer
     * @return base64 for URLs, without padding
     */
    public static String random(int bytes) {
        byte[] data = new byte[bytes];
        RANDOM.nextBytes(data);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    /** SHA-256 in hex. Tokens are long random values, so a plain hash is enough to store them. */
    public static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Tokens() {}
}
