package com.github.nikipo.ussoi.media.record;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Date;
import java.util.GregorianCalendar;

public class RecordingFileNameTest {

    private static final Date TIME = new GregorianCalendar(2026, 11, 24, 0, 58, 33).getTime();
    private static final Date LATER = new GregorianCalendar(2026, 11, 24, 13, 5, 7).getTime();

    @Test
    public void theFolderSortsByTime() {
        assertEquals("2026-12-24_00-58-33", RecordingFileName.folderFor(TIME));
    }

    @Test
    public void theFileHasItsOwnTimeAndTheCamera() {
        RecordingFileName name = new RecordingFileName("2026-12-24_00-58-33", "USB 2");
        assertEquals("2026-12-24_00-58-33", name.folder());
        assertEquals("00-58-33_USB2.mp4", name.of(TIME, 1));
        assertEquals("13-05-07_USB2.mp4", name.of(LATER, 1));
    }

    @Test
    public void numbersThePartsAfterTheFirst() {
        assertEquals("13-05-07_Back_part2.mp4", new RecordingFileName("x", "Back").of(LATER, 2));
    }
}
