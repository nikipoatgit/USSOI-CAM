package com.github.nikipo.ussoi.media.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import ussoi.v1.MultiCamera;

/** Which cameras may run together, how many, and which ones are there. */
public class SeveralCamerasTest {

    private static void assertLimits(int view, int recordings, MultiCamera limits) {
        assertEquals(view, limits.getMaxViewCameras());
        assertEquals(recordings, limits.getMaxRecordings());
    }

    @Test
    public void withoutCombinationsOneBuiltInCameraRunsAtATime() {
        CameraCombinations none = new CameraCombinations(Collections.emptySet());
        assertTrue(none.allow(List.of()));
        assertTrue(none.allow(List.of("0")));
        assertFalse(none.allow(List.of("0", "1")));
        assertEquals(1, none.most(List.of("0", "1")));
        assertEquals(0, none.most(List.of()));
    }

    @Test
    public void aPartOfACombinationMayRunToo() {
        CameraCombinations some = new CameraCombinations(Set.of(Set.of("0", "1", "2"), Set.of("1", "3")));
        assertTrue(some.allow(List.of("2", "0")));
        assertFalse(some.allow(List.of("0", "3")));
        assertEquals(List.of(List.of("0", "1"), List.of("1", "3")), some.among(List.of("3", "1", "0")));
        assertEquals(List.of(), some.among(List.of("0", "3")));
        assertEquals(3, some.most(List.of("0", "1", "2", "3")));
        assertEquals("a camera the app cannot use does not count", 2, some.most(List.of("0", "1", "3")));
    }

    @Test
    public void limitsFollowCamerasAndEncoders() {
        assertNull(MultiCameraLimits.of(1, 1, 0, false, 8));
        assertNull(MultiCameraLimits.of(0, 0, 0, true, 8));
        assertLimits(1, 1, MultiCameraLimits.of(2, 1, 0, false, 8));
        assertLimits(2, 2, MultiCameraLimits.of(3, 2, 0, false, 8));
        assertLimits(2, 1, MultiCameraLimits.of(3, 2, 0, false, 2));
        assertLimits(1, 1, MultiCameraLimits.of(1, 1, 0, true, 3));
        assertLimits(1, 1, MultiCameraLimits.of(2, 1, 0, true, 8)); // no pair of its cameras can run
        assertLimits(2, 2, MultiCameraLimits.of(2, 1, 1, true, 8));
        assertLimits(4, 4, MultiCameraLimits.of(2, 2, 3, true, 16));
        assertLimits(1, 1, MultiCameraLimits.of(2, 1, 0, false, 0));
    }

    @Test
    public void aCameraThatIsGoneKeepsItsPlaceAndIsReadAgain() {
        List<String> reads = new ArrayList<>();
        SeenCameras<String> start = new SeenCameras<String>().update(List.of("0", "1", "depth"), id -> {
            reads.add(id);
            return id.equals("depth") ? null : "first " + id;
        });
        assertEquals(List.of("0", "1", "depth"), reads);
        assertSame(start, start.update(List.of("1", "0", "depth"), id -> null));

        SeenCameras<String> gone = start.update(List.of("0"), id -> "wrong");
        assertFalse(gone.isConnected("1"));
        assertEquals("first 1", gone.all().get("1"));

        SeenCameras<String> back = gone.update(List.of("0", "2", "1"), id -> "second " + id);
        assertTrue(back.isConnected("1"));
        assertEquals(List.of("0", "1", "2"), new ArrayList<>(back.all().keySet()));
        assertEquals(List.of("first 0", "second 1", "second 2"), new ArrayList<>(back.all().values()));
        assertFalse("older lists do not change", start.all().containsKey("2"));
    }
}
