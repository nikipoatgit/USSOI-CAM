package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.bouncycastle.pqc.crypto.xwing.XWingKEMExtractor;
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters;
import org.junit.Before;
import org.junit.Test;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Properties;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class SealedBoxTest {

    private static final int ENCAPSULATION_BYTES = 1120;

    /** The message that server and web test too. */
    private final Properties shared = new Properties();

    @Before
    public void load() throws Exception {
        try (Reader file = Files.newBufferedReader(Paths.get("../../proto/sealed-box-test.properties"))) {
            shared.load(file);
        }
    }

    private String open(String purpose, String base64) throws GeneralSecurityException {
        byte[] sealed = Base64.getDecoder().decode(base64);
        byte[] seed = Base64.getDecoder().decode(shared.getProperty("seed"));
        byte[] material = SealedBox.expand(new XWingKEMExtractor(new XWingPrivateKeyParameters(seed))
                .extractSecret(Arrays.copyOf(sealed, ENCAPSULATION_BYTES)));
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(material, 0, 32, "AES"),
                new GCMParameterSpec(128, material, 32, 12));
        cipher.updateAAD(purpose.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(sealed, ENCAPSULATION_BYTES, sealed.length - ENCAPSULATION_BYTES),
                StandardCharsets.UTF_8);
    }

    @Test
    public void derivesTheSameKeyAsTheOtherSides() throws Exception {
        assertEquals(shared.getProperty("message"), open(shared.getProperty("purpose"), shared.getProperty("sealed")));
    }

    @Test
    public void whatItSealsOpensOnlyForItsPath() throws Exception {
        String sealed = SealedBox.seal(shared.getProperty("publicKey"), "/api/a", "secret".getBytes(StandardCharsets.UTF_8));
        assertEquals("secret", open("/api/a", sealed));
        assertThrows(GeneralSecurityException.class, () -> open("/api/b", sealed));
    }

    @Test
    public void aBrokenServerKeyIsAnErrorThatTheLoginCatches() {
        for (String key : new String[]{"", "AAAA", "not base64 !"}) {
            assertThrows(RuntimeException.class, () -> SealedBox.seal(key, "/api/a", new byte[1]));
            try {
                SealedBox.seal(key, "/api/a", new byte[1]);
            } catch (GeneralSecurityException | IllegalArgumentException | IllegalStateException expected) {
                // the exceptions that LoginClient handles
            }
        }
    }
}
