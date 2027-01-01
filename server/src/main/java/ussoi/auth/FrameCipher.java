package ussoi.auth;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/**
 * Encrypts the frames of one socket with a key that both ends already have, as described under "Encrypted browsing" in
 * proto/README.md: AES-256-GCM, with the number of the frame as nonce. So a frame that is changed, left out, repeated
 * or sent back does not open. The two ends use different nonces, so they can share the key.
 *
 * <p>One object belongs to one end of one socket, and one thread at a time uses it. {@link ussoi.browse.BrowseSession}
 * has one for the phone and one for the browser. A key must never be used for a second socket.
 */
public final class FrameCipher {
    public static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    /** First byte of a nonce. It keeps the three uses of a key apart. */
    private static final byte TO_SERVER = 1, FROM_SERVER = 2, SAVED = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;
    private long sent;
    private long received;

    /** @param key 32 random bytes */
    public FrameCipher(byte[] key) {
        this.key = key(key);
    }

    /** Makes the key for one socket. */
    public static byte[] newKey() {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        return key;
    }

    /** Encrypts the next frame from the server. */
    public byte[] seal(byte[] message) {
        try {
            return cipher(Cipher.ENCRYPT_MODE, key, nonce(FROM_SERVER, sent++)).doFinal(message);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM does not work", e);
        }
    }

    /**
     * Decrypts the next frame to the server. After a failure the socket must be closed.
     *
     * @throws GeneralSecurityException if it is not exactly the next frame that the other end encrypted
     */
    public byte[] open(byte[] frame) throws GeneralSecurityException {
        return cipher(Cipher.DECRYPT_MODE, key, nonce(TO_SERVER, received++)).doFinal(frame);
    }

    /**
     * Encrypts something saved for the browser that has this key, outside of the socket and in any order.
     *
     * @return the random nonce, then the encrypted message with its tag
     */
    public static byte[] sealSaved(byte[] key, byte[] message) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        nonce[0] = SAVED;
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, key(key), nonce).doFinal(message);
            return ByteBuffer.allocate(NONCE_BYTES + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM does not work", e);
        }
    }

    private static SecretKeySpec key(byte[] key) {
        if (key.length != KEY_BYTES) throw new IllegalArgumentException("a key has 32 bytes");
        return new SecretKeySpec(key, "AES");
    }

    private static byte[] nonce(byte use, long number) {
        return ByteBuffer.allocate(NONCE_BYTES).put(0, use).putLong(4, number).array();
    }

    private static Cipher cipher(int mode, SecretKeySpec key, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        return cipher;
    }
}
