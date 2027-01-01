package com.github.nikipo.ussoi.media.record;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Where the files of one camera go and how they are called, as in {@code 2026-12-24_00-58-33/00-58-33_USB2.mp4}. The
 * folder says when the recording began, and all cameras that record together share it. The file says when it begins
 * itself, which is later for a camera that was unplugged and came back. All times are in the phone's time zone.
 */
final class RecordingFileName {
    private final String folder;
    private final String camera;

    /**
     * @param folder from {@link #folderFor}
     * @param camera the name of the camera for people
     */
    RecordingFileName(String folder, String camera) {
        this.folder = folder;
        this.camera = camera.replaceAll("[^A-Za-z0-9]", "");
    }

    /** The name of the folder for recordings that begin at this time. */
    static String folderFor(Date time) {
        return format("yyyy-MM-dd_HH-mm-ss", time);
    }

    /** The name of the folder, inside the videos folder. */
    String folder() {
        return folder;
    }

    /**
     * The name of a file, without the folder.
     *
     * @param time when the file begins
     * @param part counts from 1; long recordings have several
     */
    String of(Date time, int part) {
        return format("HH-mm-ss", time) + "_" + camera + (part == 1 ? "" : "_part" + part) + ".mp4";
    }

    private static String format(String pattern, Date time) {
        return new SimpleDateFormat(pattern, Locale.US).format(time);
    }
}
