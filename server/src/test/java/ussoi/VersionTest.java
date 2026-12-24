package ussoi;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionTest {
    @Test
    void aNewerServerStillTakesOlderApps() {
        assertNull(Version.problem(3, 3, 5));
        assertNull(Version.problem(5, 3, 5));
        assertEquals("This app is too old for the server. Update the app.", Version.problem(2, 3, 5));
        assertEquals("This app is newer than the server. Update the server.", Version.problem(6, 3, 5));
    }

    @Test
    void theBuildFillsInTheVersions() {
        assertTrue(Version.SERVER.matches("\\d+\\.\\d+\\.\\d+"), Version.SERVER);
        assertTrue(Version.OLDEST_PROTOCOL >= 3 && Version.OLDEST_PROTOCOL <= Version.PROTOCOL);
    }
}
