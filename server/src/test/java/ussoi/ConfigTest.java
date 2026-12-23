package ussoi;

import org.junit.jupiter.api.Test;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {
    @Test
    void startsWithoutAnySettings() throws Exception {
        Config c = Config.parse(new Properties(), Map.of());
        assertEquals(8080, c.httpPort());
        assertEquals(2, c.stunUrls().size());
        assertFalse(c.tlsEnabled());
    }

    @Test
    void environmentWinsOverFile() throws Exception {
        Properties p = new Properties();
        p.setProperty("http.port", "9000");
        p.setProperty("ice.stun", "");
        Config c = Config.parse(p, Map.of("USSOI_HTTP_PORT", "9001", "USSOI_TRUSTPROXY", "true"));
        assertEquals(9001, c.httpPort());
        assertTrue(c.trustProxy());
        assertTrue(c.stunUrls().isEmpty());
    }

    @Test
    void reportsEveryProblemAtOnce() {
        Properties p = new Properties();
        p.setProperty("http.port", "abc");
        p.setProperty("http.prot", "1");
        p.setProperty("tls.enabled", "true");
        p.setProperty("ice.turn.urls", "http://x");
        String message = assertThrows(Config.InvalidConfig.class, () -> Config.parse(p, Map.of())).getMessage();
        for (String part : new String[]{"http.port must be", "Unknown key http.prot", "tls.cert is required",
                "must start with turn:", "must be set together"}) {
            assertTrue(message.contains(part), part);
        }
    }

    @Test
    void theExampleFileIsValid() throws Exception {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(Path.of("server.properties.example"))) {
            p.load(r);
        }
        Config.parse(p, Map.of());
    }
}
