package com.github.nikipo.ussoi.browse;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okio.ByteString;

/**
 * Encrypts the frames of one {@link BrowseSession} with the key that the server made for it, as described under
 * "Encrypted browsing" in proto/README.md: AES-256-GCM, with the number of the frame as nonce. So a frame that is
 * changed, left out, repeated or sent back does not open.
 * Used for one socket only. {@link #seal} belongs to one thread and {@link #open} to one, which may be another.
 */
final class FrameCipher {

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    /** First byte of a nonce. Both directions use the same key, so their nonces must differ. */
    private static final byte TO_SERVER = 1;
    private static final byte FROM_SERVER = 2;

    private final SecretKeySpec key;
    private long sent;
    private long received;

    /**
     * @param key 32 bytes
     * @throws GeneralSecurityException if it has another length
     */
    FrameCipher(byte[] key) throws GeneralSecurityException {
        if (key.length != KEY_BYTES) throw new GeneralSecurityException("The key has a wrong length");
        this.key = new SecretKeySpec(key, "AES");
    }

    /** Encrypts the next frame to the server. */
    ByteString seal(byte[] message) {
        try {
            return ByteString.of(run(Cipher.ENCRYPT_MODE, TO_SERVER, sent++, message));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM does not work", e);
        }
    }

    /**
     * Decrypts the next frame from the server. After a failure the socket must be closed.
     *
     * @throws GeneralSecurityException if it is not exactly the next frame that the server encrypted
     */
    byte[] open(ByteString frame) throws GeneralSecurityException {
        return run(Cipher.DECRYPT_MODE, FROM_SERVER, received++, frame.toByteArray());
    }

    private byte[] run(int mode, byte use, long number, byte[] input) throws GeneralSecurityException {
        byte[] nonce = new byte[NONCE_BYTES];
        nonce[0] = use;
        ByteBuffer.wrap(nonce).putLong(4, number);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        return cipher.doFinal(input);
    }
}
