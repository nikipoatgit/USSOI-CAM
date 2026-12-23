package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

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

import ussoi.v1.IceServers;

public class SealedBoxTest {

    /** The messages that server and web test too. */
    private final Properties shared = new Properties();
    private final Properties ice = new Properties();

    @Before
    public void load() throws Exception {
        load(shared, "sealed-box-test.properties");
        load(ice, "sealed-ice-test.properties");
    }

    private static void load(Properties target, String name) throws Exception {
        try (Reader file = Files.newBufferedReader(Paths.get("../../proto", name))) {
            target.load(file);
        }
    }

    private static byte[] bytes(Properties from, String name) {
        return Base64.getDecoder().decode(from.getProperty(name));
    }

    private String open(String purpose, String sealed) throws GeneralSecurityException {
        return new String(new SealedBox.Key(bytes(shared, "seed")).open(purpose, Base64.getDecoder().decode(sealed)),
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
    public void opensTheIceServersThatTheOtherSidesTestToo() throws Exception {
        SealedBox.Key key = new SealedBox.Key(bytes(ice, "seed"));
        assertArrayEquals(bytes(ice, "publicKey"), key.publicKey());
        assertEquals("ice for phone " + ice.getProperty("phoneRequestId"), ice.getProperty("phonePurpose"));
        byte[] message = key.open(ice.getProperty("phonePurpose"), bytes(ice, "phoneSealed"));
        assertArrayEquals(bytes(ice, "message"), message);
        assertFalse(IceServers.parseFrom(message).getServersList().isEmpty());
        assertArrayEquals(message, key.open(ice.getProperty("browserPurpose"), bytes(ice, "browserSealed")));
    }

    @Test
    public void iceServersOpenOnlyForTheirReceiverRequestAndKey() {
        SealedBox.Key key = new SealedBox.Key(bytes(ice, "seed"));
        byte[] sealed = bytes(ice, "phoneSealed");
        String purpose = ice.getProperty("phonePurpose");
        assertThrows(GeneralSecurityException.class, () -> key.open(purpose + "0", sealed));
        assertThrows(GeneralSecurityException.class, () -> key.open(ice.getProperty("browserPurpose"), sealed));
        assertThrows(GeneralSecurityException.class, () -> key.open(purpose, bytes(ice, "browserSealed")));
        assertThrows(GeneralSecurityException.class, () -> new SealedBox.Key().open(purpose, sealed));
    }

    @Test
    public void aBrokenBoxIsAlwaysASecurityException() {
        SealedBox.Key key = new SealedBox.Key();
        byte[] ones = new byte[1136];
        Arrays.fill(ones, (byte) 0xff);
        for (byte[] box : new byte[][]{new byte[0], new byte[1120], new byte[1135], new byte[1136], ones}) {
            assertThrows(GeneralSecurityException.class, () -> key.open("ice for phone r1", box));
        }
    }

    @Test
    public void anEmptyMessageOpens() throws Exception {
        SealedBox.Key key = new SealedBox.Key();
        String sealed = SealedBox.seal(Base64.getEncoder().encodeToString(key.publicKey()), "a", new byte[0]);
        assertEquals(0, key.open("a", Base64.getDecoder().decode(sealed)).length);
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
