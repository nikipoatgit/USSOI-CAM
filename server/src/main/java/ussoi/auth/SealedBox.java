package ussoi.auth;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMExtractor;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMGenerator;
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters;
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Opens what phones and browsers encrypt for this server, and encrypts for them, as described in proto/README.md:
 * X-Wing (ML-KEM-768 and X25519 together) agrees on a key, AES-256-GCM encrypts with it. The key pair of the server is
 * new for each server process and never stored, so a recorded login stays closed even if this computer is taken later.
 */
public final class SealedBox {
    private static final int SEED_BYTES = 32;
    /** Length of the X-Wing ciphertext, which stands before the encrypted message. */
    private static final int ENCAPSULATION_BYTES = 1120;
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final byte[] INFO = "USSOI sealed box v1".getBytes(StandardCharsets.US_ASCII);

    private final XWingPrivateKeyParameters key;
    private final String publicKey;

    public SealedBox() {
        this(randomSeed());
    }

    /** With a fixed key pair, for tests. */
    SealedBox(byte[] seed) {
        key = new XWingPrivateKeyParameters(seed);
        publicKey = Base64.getEncoder().encodeToString(key.getPublicKeyParameters().getEncoded());
    }

    private static byte[] randomSeed() {
        byte[] seed = new byte[SEED_BYTES];
        new SecureRandom().nextBytes(seed);
        return seed;
    }

    /** The X-Wing public key of this server in base64. */
    public String publicKey() {
        return publicKey;
    }

    /**
     * Decrypts a message for this server.
     *
     * @param purpose the API path the message was made for; it does not open for another one
     * @param base64 X-Wing ciphertext, then the encrypted message with its tag
     * @throws GeneralSecurityException if it is damaged, or made for another key or purpose
     */
    public byte[] open(String purpose, String base64) throws GeneralSecurityException {
        try {
            byte[] sealed = Base64.getDecoder().decode(base64);
            if (sealed.length < ENCAPSULATION_BYTES + TAG_BYTES) throw new GeneralSecurityException("too short");
            byte[] secret = new XWingKEMExtractor(key).extractSecret(Arrays.copyOf(sealed, ENCAPSULATION_BYTES));
            return cipher(Cipher.DECRYPT_MODE, secret, purpose).doFinal(sealed, ENCAPSULATION_BYTES, sealed.length - ENCAPSULATION_BYTES);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new GeneralSecurityException("not a sealed box", e);
        }
    }

    /**
     * Encrypts a message for a phone or browser.
     *
     * @param publicKey of the receiver, who can open the result only with the same purpose
     * @param purpose what the message is for, see proto/README.md
     * @return X-Wing ciphertext, then the encrypted message with its tag
     * @throws GeneralSecurityException if the public key is not usable
     */
    public static byte[] seal(byte[] publicKey, String purpose, byte[] message) throws GeneralSecurityException {
        try {
            SecretWithEncapsulation shared = new XWingKEMGenerator(new SecureRandom())
                    .generateEncapsulated(new XWingPublicKeyParameters(publicKey));
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, shared.getSecret(), purpose).doFinal(message);
            byte[] sealed = Arrays.copyOf(shared.getEncapsulation(), ENCAPSULATION_BYTES + encrypted.length);
            System.arraycopy(encrypted, 0, sealed, ENCAPSULATION_BYTES, encrypted.length);
            return sealed;
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new GeneralSecurityException("not a usable public key", e);
        }
    }

    /** AES-256-GCM with the key and nonce made from the secret. The purpose is bound to the message but not sent. */
    private static Cipher cipher(int mode, byte[] secret, String purpose) throws GeneralSecurityException {
        byte[] material = expand(secret);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(material, 0, KEY_BYTES, "AES"),
                new GCMParameterSpec(TAG_BYTES * 8, material, KEY_BYTES, NONCE_BYTES));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    /** HKDF with SHA-256 and no salt. The nonce may come from it too, because every message has its own key. */
    private static byte[] expand(byte[] secret) throws GeneralSecurityException {
        byte[] pseudoRandomKey = hmac(new byte[32], secret);
        byte[] first = hmac(pseudoRandomKey, INFO, new byte[]{1});
        byte[] second = hmac(pseudoRandomKey, first, INFO, new byte[]{2});
        byte[] material = Arrays.copyOf(first, KEY_BYTES + NONCE_BYTES);
        System.arraycopy(second, 0, material, KEY_BYTES, NONCE_BYTES);
        return material;
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) mac.update(part);
        return mac.doFinal();
    }
}
