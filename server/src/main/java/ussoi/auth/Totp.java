package ussoi.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.OptionalLong;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** The six digits of authenticator apps (RFC 6238 with SHA-1 and steps of 30 s, which all of them know). */
public final class Totp {
    /** Shortest and longest secret in bytes. */
    public static final int MIN_SECRET = 16;
    public static final int MAX_SECRET = 64;
    private static final long STEP_MS = 30_000;
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    /**
     * Checks a code. The one before and the one after also count, because clocks differ.
     *
     * @param secret without bytes, no code fits
     * @return the time step that it belongs to, empty for a wrong code. The caller makes sure it is used only once
     */
    public static OptionalLong verify(byte[] secret, String code, long nowMs) {
        if (secret.length == 0) return OptionalLong.empty();
        long now = nowMs / STEP_MS;
        for (long step = now - 1; step <= now + 1; step++) {
            if (MessageDigest.isEqual(code(secret, step).getBytes(US_ASCII), code.getBytes(US_ASCII))) return OptionalLong.of(step);
        }
        return OptionalLong.empty();
    }

    /** The code of one time step. */
    public static String code(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int number = ByteBuffer.wrap(hash).getInt(hash[hash.length - 1] & 15) & Integer.MAX_VALUE;
            return String.format("%06d", number % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 does not work", e);
        }
    }

    /**
     * Reads a secret as authenticator apps write it.
     *
     * @throws IllegalArgumentException if it is not base32, too short or too long
     */
    public static byte[] decode(String base32) {
        byte[] result = new byte[base32.length() * 5 / 8];
        if (result.length < MIN_SECRET || result.length > MAX_SECRET) throw new IllegalArgumentException("wrong length");
        int bits = 0;
        int count = 0;
        int at = 0;
        for (char c : base32.toCharArray()) {
            int value = BASE32.indexOf(c);
            if (value < 0) throw new IllegalArgumentException("not base32");
            bits = bits << 5 | value;
            count += 5;
            if (count >= 8) {
                count -= 8;
                result[at++] = (byte) (bits >> count);
            }
        }
        return result;
    }

    private Totp() {}
}
