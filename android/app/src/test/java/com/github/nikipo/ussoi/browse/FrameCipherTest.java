package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Before;
import org.junit.Test;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.util.Properties;

import okio.ByteString;

public class FrameCipherTest {

    /** The frames that server and web test too. */
    private final Properties shared = new Properties();

    @Before
    public void load() throws Exception {
        try (Reader file = Files.newBufferedReader(Paths.get("../../proto/browse-frames-test.properties"))) {
            shared.load(file);
        }
    }

    private ByteString bytes(String name) {
        return ByteString.decodeBase64(shared.getProperty(name));
    }

    private FrameCipher phone() throws GeneralSecurityException {
        return new FrameCipher(bytes("key").toByteArray());
    }

    @Test
    public void makesAndOpensTheSameFramesAsTheServer() throws Exception {
        FrameCipher phone = phone();
        assertEquals(bytes("toServerFrame0"), phone.seal(shared.getProperty("toServerText0").getBytes()));
        assertEquals(bytes("toServerFrame1"), phone.seal(shared.getProperty("toServerText1").getBytes()));
        assertEquals(shared.getProperty("fromServerText0"), new String(phone.open(bytes("fromServerFrame0"))));
    }

    @Test
    public void onlyTheNextFrameOfTheServerOpens() throws Exception {
        FrameCipher phone = phone();
        phone.open(bytes("fromServerFrame0"));
        assertThrows(GeneralSecurityException.class, () -> phone.open(bytes("fromServerFrame0")));
        assertThrows(GeneralSecurityException.class, () -> phone().open(bytes("toServerFrame0")));
        assertThrows(GeneralSecurityException.class, () -> phone().open(ByteString.EMPTY));
        assertThrows(GeneralSecurityException.class, () -> new FrameCipher(new byte[16]));
    }
}
