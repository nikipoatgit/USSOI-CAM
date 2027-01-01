package com.github.nikipo.ussoi.media.record;

import android.view.Surface;

import com.github.nikipo.ussoi.media.Completion;

import ussoi.v1.Error;

/**
 * Writes the video of one camera from {@link #start} to {@link #finish}, long ones to several files. Used once, on the
 * media thread, where all results arrive. {@link Recorder} does it in the app, and tests use a fake.
 */
interface RecordingFile {
    /** What happens without a request. */
    interface Listener {
        /** The recorder stopped by itself. The caller must still call {@link #finish}. */
        void onRecorderFault(Error error);

        /**
         * A file is complete. Long recordings report several.
         *
         * @param name the name asked for, with the folder of the recording
         */
        void onFileSaved(String name);
    }

    /** Receives the result of {@link #prepare}. */
    interface Prepared {
        /** @param surface what the camera writes to, or {@code null} if there is an error */
        void done(Surface surface, Error error);
    }

    /** Creates the first file and sets up the encoder. The camera then writes to the surface in the result. */
    void prepare(Prepared result);

    /** Starts writing. Call once the camera runs with the surface of {@link #prepare}. */
    void start(Completion result);

    /**
     * Completes the file and releases everything. Works in every state, also after a failed {@link #prepare}. It must
     * always be called, once the camera no longer writes to the surface.
     *
     * @param result gets an error if the last file may be missing or damaged
     */
    void finish(Completion result);
}
