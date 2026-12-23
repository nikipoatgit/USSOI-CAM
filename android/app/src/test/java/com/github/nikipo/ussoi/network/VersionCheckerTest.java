package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;

public class VersionCheckerTest {

    @Test
    public void findsTheHighestNewerAppRelease() {
        assertEquals("3.10.0", VersionChecker.newest("3.0.0", Arrays.asList("v3.2.0", "v3.10.0", "v2.9.9", "v.3.1")));
    }

    @Test
    public void ignoresServerReleasesAndOtherTags() {
        assertNull(VersionChecker.newest("3.0.0", Arrays.asList("server-v9.0.0", "server-9.0.0", "nightly", "v3.0.0")));
    }
}
