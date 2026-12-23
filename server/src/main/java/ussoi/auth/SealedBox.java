package ussoi.auth;

import org.bouncycastle.pqc.crypto.xwing.XWingKEMExtractor;
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters;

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
 * Opens what phones and browsers encrypt for this server, as described in proto/README.md: X-Wing (ML-KEM-768 and
 * X25519 together) agrees on a key, AES-256-GCM encrypts with it. The key pair is new for each server process and never
 * stored, so a recorded login stays closed even if this computer is taken later.
 */
public final class SealedBox {
    private static final int SEED_BYTES = 32;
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

    SealedBox(byte[] seed) {
        key = new XWingPrivateKeyParameters(seed);
        publicKey = Base64.getEncoder().encodeToString(key.getPublicKeyParameters().getEncoded());
    }

    private static byte[] randomSeed() {
        byte[] seed = new byte[SEED_BYTES];
        new SecureRandom().nextBytes(seed);
        return seed;
    }

    public String publicKey() {
        return publicKey;
    }

    /** @param purpose the API path the message was made for; it does not open for another one */
    public byte[] open(String purpose, String base64) throws GeneralSecurityException {
        try {
            byte[] sealed = Base64.getDecoder().decode(base64);
            if (sealed.length < ENCAPSULATION_BYTES + TAG_BYTES) throw new GeneralSecurityException("too short");
            byte[] secret = new XWingKEMExtractor(key).extractSecret(Arrays.copyOf(sealed, ENCAPSULATION_BYTES));
            byte[] material = expand(secret);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 0, KEY_BYTES, "AES"),
                    new GCMParameterSpec(TAG_BYTES * 8, material, KEY_BYTES, NONCE_BYTES));
            cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(sealed, ENCAPSULATION_BYTES, sealed.length - ENCAPSULATION_BYTES);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new GeneralSecurityException("not a sealed box", e);
        }
    }

    /** HKDF with SHA-256 and no salt. The nonce may come from it too, because every message has its own key. */
    static byte[] expand(byte[] secret) throws GeneralSecurityException {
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
