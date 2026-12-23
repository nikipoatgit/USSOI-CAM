package ussoi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        assertTrue(c.lanAnnounce());
        assertFalse(c.lanName().isBlank());
    }

    @Test
    void environmentWinsOverFile() throws Exception {
        Properties p = new Properties();
        p.setProperty("http.port", "9000");
        p.setProperty("ice.stun", "");
        Config c = Config.parse(p, Map.of("USSOI_HTTP_PORT", "9001", "USSOI_TRUSTPROXY", "forwarded"));
        assertEquals(9001, c.httpPort());
        assertEquals(Config.Proxy.FORWARDED, c.proxy());
        assertTrue(c.stunUrls().isEmpty());
    }

    @Test
    void reportsEveryProblemAtOnce() {
        Properties p = new Properties();
        p.setProperty("http.port", "abc");
        p.setProperty("http.prot", "1");
        p.setProperty("tls.enabled", "true");
        p.setProperty("ice.turn.urls", "http://x");
        p.setProperty("trustProxy", "true");
        p.setProperty("web.root", "");
        p.setProperty("lan.name", "\u00e9".repeat(28));
        String message = assertThrows(Config.InvalidConfig.class, () -> Config.parse(p, Map.of())).getMessage();
        for (String part : new String[]{"http.port must be", "Unknown key http.prot", "tls.cert is required",
                "must start with turn:", "must be set together",
                "trustProxy must be", "lan.name is too long", "web.root must not be empty"}) {
            assertTrue(message.contains(part), part);
        }
    }

    @Test
    void aPathThatTheSystemCannotUseIsReportedLikeOtherProblems() {
        Properties p = new Properties();
        p.setProperty("data.dir", "da\0ta");
        p.setProperty("http.port", "abc");
        String message = assertThrows(Config.InvalidConfig.class, () -> Config.parse(p, Map.of())).getMessage();
        assertTrue(message.contains("data.dir is not a valid path"));
        assertTrue(message.contains("http.port must be"));
    }

    @Test
    void secretsMayNotLieInTheWebFolder(@TempDir Path dir) throws Exception {
        Properties p = new Properties();
        p.setProperty("web.root", dir.resolve("dist/../").toString());
        p.setProperty("data.dir", dir.resolve("data").toString());
        String message = assertThrows(Config.InvalidConfig.class, () -> Config.parse(p, Map.of())).getMessage();
        assertTrue(message.contains("must not contain data.dir"));

        Path link = Files.createSymbolicLink(dir.resolve("link"), Files.createDirectory(dir.resolve("site")));
        p.setProperty("web.root", link.toString());
        p.setProperty("data.dir", link.resolve("new/data").toString());
        message = assertThrows(Config.InvalidConfig.class, () -> Config.parse(p, Map.of())).getMessage();
        assertTrue(message.contains("must not contain data.dir"));

        Path file = Files.writeString(dir.resolve("server.properties"), "web.root=" + dir);
        message = assertThrows(Config.InvalidConfig.class,
                () -> Config.load(new String[]{"--config=" + file}, Map.of())).getMessage();
        assertTrue(message.contains("must not contain the config file"));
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
