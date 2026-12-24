package com.github.nikipo.ussoi.media.record;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Surface;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import java.io.IOException;
import java.util.Date;
import java.util.function.Supplier;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * Writes one recording. Files can be slow, so everything runs on the recorder's own thread and results
 * go to the media thread. Long recordings continue in a new file before the 4 GB limit of MP4.
 * {@link RecordingService} makes one for each recording and calls {@link #prepare}, {@link #start} and {@link #finish}
 * in this order. {@code finish} must always be called, because it ends the thread.
 */
final class Recorder {
    /** What happens without a request. Called on the media thread. */
    interface Listener {
        /** The recorder stopped by itself. The caller must still call {@link #finish}. */
        void onRecorderFault(Error error);

        /**
         * A file is complete. Long recordings report several.
         *
         * @param name the name asked for, without a folder
         */
        void onFileSaved(String name);
    }

    /** Receives the result of {@link #prepare} on the media thread. */
    interface Prepared {
        /** Exactly one argument is null. */
        void done(Surface surface, Error error);
    }

    /** One file of the recording, open for writing. */
    private static final class Part {
        final DocumentFile document;
        final ParcelFileDescriptor descriptor;
        final String name;

        Part(DocumentFile document, ParcelFileDescriptor descriptor, String name) {
            this.document = document;
            this.descriptor = descriptor;
            this.name = name;
        }
    }

    private static final String COMPONENT = "recorder";
    /** A little below the 4 GB limit of MP4. */
    private static final long MAX_FILE_BYTES = 3_900_000_000L;
    /** An unfinished file above this size may hold video worth repairing, so it is kept. */
    private static final long LEFTOVER_BYTES = 64 * 1024;
    /** A recorder that is stopped sooner may not have received its first frame yet. */
    private static final long FIRST_FRAME_MS = 1_000;
    /** From this rate on the encoder must be told how fast it has to run. */
    private static final int HIGH_SPEED_FPS = 100;
    private static final int AUDIO_SAMPLE_RATE = 48_000;
    private static final int AUDIO_BITRATE = 128_000;

    private final Context context;
    private final Supplier<DocumentFile> folder;
    private final String mode;
    private final VideoConfig video;
    private final boolean audio;
    private final Handler media;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("ussoi-recorder");
    private final Handler handler;

    // Recorder thread only.
    private MediaRecorder recorder;
    private Part part;
    /** The file that takes over when the current one is full, or {@code null}. */
    private Part nextPart;
    private boolean started;
    /** Time since boot, not the time of day. */
    private long startedAtMs;
    private int partNumber;

    /**
     * Starts the thread, but opens nothing yet.
     *
     * @param folder the videos folder, or {@code null} from it if there is none; asked on the recorder thread
     * @param mode   first word of the file name, from {@link RecordingFileName#mode}
     * @param media  handler of the media thread, where all results go
     */
    Recorder(Context context, Supplier<DocumentFile> folder, String mode, VideoConfig video, boolean audio,
             Handler media, Listener listener) {
        this.context = context;
        this.folder = folder;
        this.mode = mode;
        this.video = video;
        this.audio = audio;
        this.media = media;
        this.listener = listener;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /** Creates the first file and sets up the encoder. The camera then writes to the surface in the result. */
    void prepare(Prepared result) {
        handler.post(() -> {
            try {
                part = createPart();
                configure();
                Surface surface = recorder.getSurface();
                media.post(() -> result.done(surface, null));
            } catch (MediaException e) {
                MediaLog.e(COMPONENT, "", "Cannot prepare the recording", e);
                media.post(() -> result.done(null, e.toProto()));
            } catch (IOException | RuntimeException e) {
                MediaLog.e(COMPONENT, "", "Cannot prepare the recording", e);
                media.post(() -> result.done(null, MediaException.error(ErrorCode.ERROR_CODE_ENCODER_ERROR,
                        "The phone's recorder does not accept this size, rate and bitrate.")));
            }
        });
    }

    /** Starts writing. Call once the camera runs with the surface of {@link #prepare}. */
    void start(Completion result) {
        handler.post(() -> {
            Error error = null;
            try {
                recorder.start();
                started = true;
                startedAtMs = SystemClock.elapsedRealtime();
            } catch (RuntimeException e) {
                MediaLog.e(COMPONENT, "", "Cannot start the recorder", e);
                error = MediaException.error(ErrorCode.ERROR_CODE_ENCODER_ERROR,
                        "The phone's recorder could not start.");
            }
            Error outcome = error;
            media.post(() -> result.done(outcome));
        });
    }

    /**
     * Completes the file and releases everything. Works in every state, also after a failed {@link #prepare}.
     * Call once the camera no longer writes to the surface. The recorder cannot be used afterwards.
     *
     * @param result gets an error if the last file may be missing or damaged
     */
    void finish(Completion result) {
        handler.post(() -> {
            Error error = null;
            boolean complete = false;
            if (started) {
                boolean justStarted = SystemClock.elapsedRealtime() - startedAtMs < FIRST_FRAME_MS;
                try {
                    recorder.stop();
                    complete = true;
                } catch (RuntimeException e) {
                    error = stopError(justStarted, e);
                }
            }
            if (recorder != null) recorder.release();
            recorder = null;
            close(part, complete);
            close(nextPart, false);
            Error outcome = error;
            media.post(() -> result.done(outcome));
            thread.quitSafely();
        });
    }

    /** The error for a recorder that did not stop cleanly. {@code null} when there was nothing to save yet. */
    private Error stopError(boolean justStarted, RuntimeException cause) {
        if (justStarted && part.document.length() < LEFTOVER_BYTES) {
            MediaLog.i(COMPONENT, "", "stopped before the first frame, so there is no file");
            return null;
        }
        MediaLog.e(COMPONENT, "", "Cannot finalise the recording", cause);
        return MediaException.error(ErrorCode.ERROR_CODE_STORAGE_ERROR,
                "The recording could not be completed. The last file may be missing or damaged.");
    }

    private void configure() throws IOException {
        recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(context) : new MediaRecorder();
        if (audio) recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
        recorder.setVideoSize(video.getWidth(), video.getHeight());
        recorder.setVideoFrameRate(video.getFps());
        recorder.setVideoEncodingBitRate(video.getBitrateBps());
        // Equal capture and playback rates keep real time, and tell the encoder to run fast enough.
        if (video.getFps() >= HIGH_SPEED_FPS) recorder.setCaptureRate(video.getFps());
        if (audio) {
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioChannels(1);
            recorder.setAudioSamplingRate(AUDIO_SAMPLE_RATE);
            recorder.setAudioEncodingBitRate(AUDIO_BITRATE);
        }
        recorder.setMaxFileSize(MAX_FILE_BYTES);
        recorder.setOutputFile(part.descriptor.getFileDescriptor());
        recorder.setOnInfoListener((r, what, extra) -> onInfo(what));
        recorder.setOnErrorListener((r, what, extra) -> {
            MediaLog.e(COMPONENT, "", "Recorder error " + what + "/" + extra, null);
            fault("The recording stopped by itself. The phone's storage may be full.");
        });
        recorder.prepare();
    }

    /**
     * Follows the size of the file. Android 8 and later ask for the next file in time and then change to it;
     * Android 7 only says that the file is full.
     */
    private void onInfo(int what) {
        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
            fault("The recording reached the largest file size this phone can write and has been stopped.");
        } else if (Build.VERSION.SDK_INT >= 26
                && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING) {
            try {
                nextPart = createPart();
                recorder.setNextOutputFile(nextPart.descriptor.getFileDescriptor());
            } catch (MediaException | IOException | RuntimeException e) {
                // The current file still ends cleanly when it is full.
                MediaLog.e(COMPONENT, "", "Cannot open the next recording file", e);
            }
        } else if (Build.VERSION.SDK_INT >= 26
                && what == MediaRecorder.MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED) {
            close(part, true);
            part = nextPart;
            nextPart = null;
        }
    }

    private void fault(String message) {
        media.post(() -> listener.onRecorderFault(
                MediaException.error(ErrorCode.ERROR_CODE_STORAGE_ERROR, message)));
    }

    /** Creates and opens the next file in the videos folder. */
    private Part createPart() throws MediaException {
        DocumentFile parent = folder.get();
        if (parent == null || !parent.canWrite()) {
            throw new MediaException(ErrorCode.ERROR_CODE_STORAGE_ERROR,
                    "The videos folder is not available. Choose the storage folder in the app again.");
        }
        String name = RecordingFileName.of(mode, new Date(), video, ++partNumber);
        DocumentFile document = null;
        ParcelFileDescriptor descriptor = null;
        Exception cause = null;
        try {
            document = parent.createFile("video/mp4", name);
            if (document != null) descriptor = context.getContentResolver().openFileDescriptor(document.getUri(), "rw");
        } catch (IOException | RuntimeException e) { // storage providers also throw SecurityException and others
            cause = e;
        }
        if (descriptor == null) {
            if (document != null) document.delete();
            throw new MediaException(ErrorCode.ERROR_CODE_STORAGE_ERROR, "The video file could not be created.", cause);
        }
        return new Part(document, descriptor, name);
    }

    /**
     * Closes a file. A complete one is reported, and an unfinished one is deleted if it is too small to be of use.
     *
     * @param closing may be {@code null}
     */
    private void close(Part closing, boolean complete) {
        if (closing == null) return;
        try {
            closing.descriptor.close();
        } catch (IOException e) {
            MediaLog.w(COMPONENT, "", "Closing the video file failed", e);
        }
        if (complete) media.post(() -> listener.onFileSaved(closing.name));
        else if (closing.document.length() < LEFTOVER_BYTES) closing.document.delete();
    }
}
