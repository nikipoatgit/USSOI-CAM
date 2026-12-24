package com.github.nikipo.ussoi.control;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMExtractor;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMGenerator;
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters;
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters;
import org.bouncycastle.util.encoders.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypts a message that only the server can read, and with {@link Key} opens one that only this phone can read, as
 * described in proto/README.md: X-Wing (ML-KEM-768 and X25519 together) agrees on a key, AES-256-GCM encrypts with it.
 * {@link LoginClient} seals the login with it, and {@link Session} opens the ICE servers of a stream.
 */
final class SealedBox {

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int SEED_BYTES = 32;
    /** Size of the X-Wing ciphertext, which is the first part of every sealed message. */
    private static final int ENCAPSULATION_BYTES = 1120;
    /** Ties the derived keys to this use. Must be the same on all sides. */
    private static final byte[] INFO = "USSOI sealed box v1".getBytes(StandardCharsets.US_ASCII);

    private SealedBox() {
    }

    /** A key pair of this phone. It stays in memory only and must never be logged. */
    static final class Key {
        private final XWingPrivateKeyParameters secret;

        Key() {
            this(randomSeed());
        }

        /**
         * For tests with a known seed.
         *
         * @param seed 32 bytes
         */
        Key(byte[] seed) {
            secret = new XWingPrivateKeyParameters(seed);
        }

        /** The public key for the server, 1216 bytes. */
        byte[] publicKey() {
            return secret.getPublicKeyParameters().getEncoded();
        }

        /**
         * Decrypts a message that was sealed for this key.
         *
         * @param purpose what the server sealed the message for; it does not open for anything else
         * @param sealed  X-Wing ciphertext, then the AES-GCM output with its tag
         * @throws GeneralSecurityException if the message is damaged, or is for another key or purpose
         */
        byte[] open(String purpose, byte[] sealed) throws GeneralSecurityException {
            if (sealed.length < ENCAPSULATION_BYTES + TAG_BITS / 8) {
                throw new GeneralSecurityException("The sealed message is too short");
            }
            byte[] shared;
            try {
                shared = new XWingKEMExtractor(secret).extractSecret(Arrays.copyOf(sealed, ENCAPSULATION_BYTES));
            } catch (IllegalArgumentException | IllegalStateException e) {
                throw new GeneralSecurityException("The sealed message has no usable key", e);
            }
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, expand(shared), purpose);
            return cipher.doFinal(sealed, ENCAPSULATION_BYTES, sealed.length - ENCAPSULATION_BYTES);
        }

        private static byte[] randomSeed() {
            byte[] seed = new byte[SEED_BYTES];
            new SecureRandom().nextBytes(seed);
            return seed;
        }
    }

    /**
     * Encrypts a message for the server.
     *
     * @param publicKey the server's X-Wing key in base64
     * @param purpose   the API path; the message does not open for another one
     * @return the sealed message in base64
     * @throws GeneralSecurityException if the encryption fails; a bad key can also give an unchecked exception
     */
    static String seal(String publicKey, String purpose, byte[] message) throws GeneralSecurityException {
        SecretWithEncapsulation shared = new XWingKEMGenerator(new SecureRandom())
                .generateEncapsulated(new XWingPublicKeyParameters(Base64.decode(publicKey)));
        byte[] encapsulation = shared.getEncapsulation();
        byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, expand(shared.getSecret()), purpose).doFinal(message);
        byte[] sealed = Arrays.copyOf(encapsulation, encapsulation.length + encrypted.length);
        System.arraycopy(encrypted, 0, sealed, encapsulation.length, encrypted.length);
        return Base64.toBase64String(sealed);
    }

    /** @param material the key followed by the nonce, from {@link #expand} */
    private static Cipher cipher(int mode, byte[] material, String purpose) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(material, 0, KEY_BYTES, "AES"),
                new GCMParameterSpec(TAG_BITS, material, KEY_BYTES, NONCE_BYTES));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    /**
     * HKDF with SHA-256 and no salt. The nonce may come from it too, because every message has its own key.
     *
     * @param secret what X-Wing agreed on
     * @return the AES key (32 bytes) followed by the nonce (12 bytes)
     */
    static byte[] expand(byte[] secret) throws GeneralSecurityException {
        byte[] pseudoRandomKey = hmac(new byte[32], secret);
        byte[] first = hmac(pseudoRandomKey, INFO, new byte[]{1});
        byte[] second = hmac(pseudoRandomKey, first, INFO, new byte[]{2});
        byte[] material = Arrays.copyOf(first, KEY_BYTES + NONCE_BYTES);
        System.arraycopy(second, 0, material, KEY_BYTES, NONCE_BYTES);
        return material;
    }

    /** HMAC-SHA256 over all parts, one after the other. */
    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) mac.update(part);
        return mac.doFinal();
    }
}
