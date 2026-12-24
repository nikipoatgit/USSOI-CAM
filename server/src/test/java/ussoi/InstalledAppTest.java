package ussoi;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class InstalledAppTest {
    @Test
    void dataIsInTheUsualFolderOfEachSystem() {
        assertEquals(Path.of("/home/a/.local/share/ussoi"), InstalledApp.userFolder("Linux", "/home/a", Map.of()));
        assertEquals(Path.of("/data/ussoi"),
                InstalledApp.userFolder("Linux", "/home/a", Map.of("XDG_DATA_HOME", "/data")));
        assertEquals(Path.of("/var/lib/ussoi"), InstalledApp.userFolder("Linux", "/home/a",
                Map.of("STATE_DIRECTORY", "/var/lib/ussoi", "XDG_DATA_HOME", "/data")));
        assertEquals(Path.of("/Users/a/Library/Application Support/USSOI"),
                InstalledApp.userFolder("Mac OS X", "/Users/a", Map.of()));
        assertEquals(Path.of("/local/USSOI"),
                InstalledApp.userFolder("Windows 11", "/home/a", Map.of("LOCALAPPDATA", "/local")));
    }

    @Test
    void relativePathsStartAtTheFolder() throws Exception {
        Properties p = new Properties();
        p.setProperty("tls.cert", "cert.pem");
        p.setProperty("web.root", "/site");
        Config c = Config.parse(p, Map.of(), Path.of("/base"));
        assertEquals(Path.of("/base/data"), c.dataDir());
        assertEquals(Path.of("/base/cert.pem"), c.tlsCert());
        assertEquals(Path.of("/site"), c.webRoot());
        assertEquals("", c.tlsKey().toString());
    }
}
