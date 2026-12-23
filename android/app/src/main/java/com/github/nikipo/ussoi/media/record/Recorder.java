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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.Supplier;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * Writes one recording. Files can be slow, so everything runs on the recorder's own thread and results
 * go to the media thread. Long recordings continue in a new file before the 4 GB limit of MP4.
 */
final class Recorder {
    interface Listener {
        void onRecorderFault(Error error);

        void onFileSaved(String name);
    }

    interface Prepared {
        /** Exactly one argument is null. */
        void done(Surface surface, Error error);
    }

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
    private static final long MAX_FILE_BYTES = 3_900_000_000L;
    /** An unfinished file above this size may hold video worth repairing, so it is kept. */
    private static final long LEFTOVER_BYTES = 64 * 1024;
    /** A recorder that is stopped sooner may not have received its first frame yet. */
    private static final long FIRST_FRAME_MS = 1_000;
    private static final int HIGH_SPEED_FPS = 100;
    private static final int AUDIO_SAMPLE_RATE = 48_000;
    private static final int AUDIO_BITRATE = 128_000;

    private final Context context;
    private final Supplier<DocumentFile> folder;
    private final VideoConfig video;
    private final boolean audio;
    private final Handler media;
    private final Listener listener;
    private final HandlerThread thread = new HandlerThread("ussoi-recorder");
    private final Handler handler;

    // Recorder thread only.
    private MediaRecorder recorder;
    private Part part;
    private Part nextPart;
    private boolean started;
    private long startedAtMs;
    private int partNumber;

    Recorder(Context context, Supplier<DocumentFile> folder, VideoConfig video, boolean audio,
             Handler media, Listener listener) {
        this.context = context;
        this.folder = folder;
        this.video = video;
        this.audio = audio;
        this.media = media;
        this.listener = listener;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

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
                media.post(() -> result.done(null, MediaException.error(ErrorCode.ERROR_CODE_ENCODER,
                        "The phone's recorder does not accept this size, rate and bitrate.")));
            }
        });
    }

    void start(Completion result) {
        handler.post(() -> {
            Error error = null;
            try {
                recorder.start();
                started = true;
                startedAtMs = SystemClock.elapsedRealtime();
            } catch (RuntimeException e) {
                MediaLog.e(COMPONENT, "", "Cannot start the recorder", e);
                error = MediaException.error(ErrorCode.ERROR_CODE_ENCODER, "The phone's recorder could not start.");
            }
            Error outcome = error;
            media.post(() -> result.done(outcome));
        });
    }

    /** Call once the camera no longer writes to the surface. The recorder cannot be used afterwards. */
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

    /** Null when there was simply nothing to save yet. */
    private Error stopError(boolean justStarted, RuntimeException cause) {
        if (justStarted && part.document.length() < LEFTOVER_BYTES) {
            MediaLog.i(COMPONENT, "", "stopped before the first frame, so there is no file");
            return null;
        }
        MediaLog.e(COMPONENT, "", "Cannot finalise the recording", cause);
        return MediaException.error(ErrorCode.ERROR_CODE_STORAGE,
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
                MediaException.error(ErrorCode.ERROR_CODE_STORAGE, message)));
    }

    private Part createPart() throws MediaException {
        DocumentFile parent = folder.get();
        if (parent == null || !parent.canWrite()) {
            throw new MediaException(ErrorCode.ERROR_CODE_STORAGE,
                    "The videos folder is not available. Choose the storage folder in the app again.");
        }
        String time = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = time + "_" + video.getWidth() + "x" + video.getHeight() + "_" + video.getFps() + "fps"
                + (++partNumber == 1 ? "" : "_part" + partNumber) + ".mp4";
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
            throw new MediaException(ErrorCode.ERROR_CODE_STORAGE, "The video file could not be created.", cause);
        }
        return new Part(document, descriptor, name);
    }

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
