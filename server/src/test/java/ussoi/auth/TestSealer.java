package ussoi.auth;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.pqc.crypto.xwing.XWingKEMGenerator;
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/** The sender's half of SealedBox, which on a real connection is the phone or the browser. */
public final class TestSealer {
    public static String seal(String publicKey, String purpose, byte[] message) throws Exception {
        SecretWithEncapsulation shared = new XWingKEMGenerator(new SecureRandom())
                .generateEncapsulated(new XWingPublicKeyParameters(Base64.getDecoder().decode(publicKey)));
        byte[] material = SealedBox.expand(shared.getSecret());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(material, 0, 32, "AES"), new GCMParameterSpec(128, material, 32, 12));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        sealed.writeBytes(shared.getEncapsulation());
        sealed.writeBytes(cipher.doFinal(message));
        return Base64.getEncoder().encodeToString(sealed.toByteArray());
    }

    private TestSealer() {}
}
