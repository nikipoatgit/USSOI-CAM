package com.github.nikipo.ussoi.control;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMGenerator;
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
 * Encrypts a message that only the server can read, as described in proto/README.md: X-Wing (ML-KEM-768 and X25519
 * together) agrees on a key, AES-256-GCM encrypts with it.
 */
final class SealedBox {

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final byte[] INFO = "USSOI sealed box v1".getBytes(StandardCharsets.US_ASCII);

    private SealedBox() {
    }

    /** @param purpose the API path; the message does not open for another one */
    static String seal(String publicKey, String purpose, byte[] message) throws GeneralSecurityException {
        SecretWithEncapsulation shared = new XWingKEMGenerator(new SecureRandom())
                .generateEncapsulated(new XWingPublicKeyParameters(Base64.decode(publicKey)));
        byte[] encapsulation = shared.getEncapsulation();
        byte[] material = expand(shared.getSecret());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(material, 0, KEY_BYTES, "AES"),
                new GCMParameterSpec(TAG_BITS, material, KEY_BYTES, NONCE_BYTES));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = cipher.doFinal(message);
        byte[] sealed = Arrays.copyOf(encapsulation, encapsulation.length + encrypted.length);
        System.arraycopy(encrypted, 0, sealed, encapsulation.length, encrypted.length);
        return Base64.toBase64String(sealed);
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
