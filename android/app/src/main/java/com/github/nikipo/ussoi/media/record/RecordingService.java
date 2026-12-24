package com.github.nikipo.ussoi.media.record;

import android.content.Context;
import android.os.Handler;
import android.view.Surface;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaPermissions;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import java.util.function.Supplier;

import ussoi.v1.Error;
import ussoi.v1.RecordingState;
import ussoi.v1.StartRecording;
import ussoi.v1.VideoConfig;

/**
 * Carries out recording requests: the state machine decides, this class drives recorder and camera.
 * {@code DefaultMediaController} makes one for each session. Everything runs on the media thread.
 */
public final class RecordingService {

    /** What the rest of the app hears about recordings. Called on the media thread. */
    public interface Listener {
        /** A complete new state, after every change. */
        void onRecordingState(RecordingState state);

        /** The recording has ended with an error. {@code requestId} is the request that started it. */
        void onRecordingFailed(Error error, String requestId);

        /** A file is complete. Long recordings have several. */
        void onRecordingSaved(String fileName, String requestId);
    }

    private final Context context;
    private final Handler media;
    private final CameraCatalog catalog;
    private final CameraEngine camera;
    private final Supplier<DocumentFile> folder;
    private final Supplier<VideoConfig> streamVideo;
    private final Listener listener;
    private final RecordingFsm fsm = new RecordingFsm(new Lifecycle());

    /** The recorder of the current recording, or {@code null}. */
    private Recorder recorder;
    private VideoConfig video = VideoConfig.getDefaultInstance();
    private boolean audio;
    private String mode = "";
    /** Time of day in milliseconds, or 0 until the recording runs. */
    private long startedAtMs;

    /**
     * @param media       handler of the media thread
     * @param folder      gives the videos folder, or {@code null} if there is none; asked on the recorder thread
     * @param streamVideo gives what is being streamed, or {@code null}
     */
    public RecordingService(Context context, Handler media, CameraCatalog catalog, CameraEngine camera,
                            Supplier<DocumentFile> folder, Supplier<VideoConfig> streamVideo, Listener listener) {
        this.context = context;
        this.media = media;
        this.catalog = catalog;
        this.camera = camera;
        this.folder = folder;
        this.streamVideo = streamVideo;
        this.listener = listener;
    }

    /** What is being recorded, also while it starts or stops. {@code null} when idle. */
    public VideoConfig activeVideo() {
        return isIdle() ? null : video;
    }

    /** Whether nothing is open, so that the session may end. */
    public boolean isIdle() {
        return fsm.state() == RecordingFsm.State.OFF || fsm.state() == RecordingFsm.State.FAILED;
    }

    /**
     * Checks the request, then starts. The reply comes when the recording runs, or with the reason why not.
     * A bitrate that is not set gets a default.
     */
    public void start(String requestId, StartRecording command, Completion reply) {
        Error refusal = fsm.refusal();
        if (refusal != null) {
            reply.done(refusal);
            return;
        }
        VideoConfig resolved = Bitrates.withRecordingDefault(command.getVideo());
        CameraPlan plan;
        try {
            plan = validate(command, resolved);
        } catch (MediaException e) {
            reply.done(e.toProto());
            return;
        }
        video = resolved;
        audio = command.getAudio();
        mode = RecordingFileName.mode(command.getMode(), plan.highSpeed);
        startedAtMs = 0;
        fsm.start(requestId, reply);
    }

    /** Stops the recording. The reply comes when the file is closed. */
    public void stop(String requestId, Completion reply) {
        fsm.stop(requestId, reply);
    }

    /** Ends the recording with the session. {@link #isIdle} is true once the file is closed. */
    public void shutdown() {
        fsm.shutdown();
    }

    /** The camera no longer delivers frames to the recording, so it ends with this error. */
    public void onCameraFault(Error error) {
        fsm.fail(error);
    }

    /**
     * Lets the camera write into the recorder, then starts it.
     *
     * @param mine the recorder the surface belongs to
     */
    private void attachCamera(Recorder mine, Surface surface) {
        CameraEngine.Output output = new CameraEngine.Output(video, true) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) {
                return surface;
            }
        };
        camera.attach(CameraEngine.Role.RECORDING, output, fsm.requestId(), error -> {
            if (error != null) fsm.fail(error);
            else if (fsm.state() == RecordingFsm.State.STARTING) mine.start(this::onStarted);
        });
    }

    private void onStarted(Error error) {
        if (error != null) {
            fsm.fail(error);
            return;
        }
        startedAtMs = System.currentTimeMillis();
        fsm.opened();
    }

    private CameraPlan validate(StartRecording command, VideoConfig resolved) throws MediaException {
        Bitrates.requireValid(resolved.getBitrateBps());
        MediaPermissions.require(context, command.getAudio());
        return CameraPlan.resolve(streamVideo.get(), resolved, catalog);
    }

    /** The state as the message for {@code DeviceState}. */
    private RecordingState snapshot() {
        RecordingState.Builder state = RecordingState.newBuilder().setPhase(phase(fsm.state()));
        if (fsm.state() == RecordingFsm.State.OFF) return state.build();
        state.setVideo(video).setStartedAtMs(startedAtMs);
        if (fsm.error() != null) state.setError(fsm.error());
        return state.build();
    }

    private static RecordingState.Phase phase(RecordingFsm.State state) {
        switch (state) {
            case STARTING:
                return RecordingState.Phase.PHASE_STARTING;
            case ON:
                return RecordingState.Phase.PHASE_ON;
            case STOPPING:
                return RecordingState.Phase.PHASE_STOPPING;
            case FAILED:
                return RecordingState.Phase.PHASE_FAILED;
            default:
                return RecordingState.Phase.PHASE_OFF;
        }
    }

    /** Opens and closes recorder and camera when the state machine says so. */
    private final class Lifecycle implements RecordingFsm.Actions {
        @Override
        public void open() {
            Recorder mine = new Recorder(context, folder, mode, video, audio, media, new RecorderEvents());
            recorder = mine;
            mine.prepare((surface, error) -> {
                if (error != null) fsm.fail(error);
                else if (fsm.state() == RecordingFsm.State.STARTING) attachCamera(mine, surface);
            });
        }

        @Override
        public void close() {
            Recorder closing = recorder;
            recorder = null;
            camera.detach(CameraEngine.Role.RECORDING, fsm.requestId(), () -> closing.finish(fsm::closed));
        }

        @Override
        public void onStateChanged() {
            listener.onRecordingState(snapshot());
            if (fsm.state() == RecordingFsm.State.FAILED) listener.onRecordingFailed(fsm.error(), fsm.requestId());
        }
    }

    /** Passes on what the recorder reports by itself. */
    private final class RecorderEvents implements Recorder.Listener {
        @Override
        public void onRecorderFault(Error error) {
            fsm.fail(error);
        }

        @Override
        public void onFileSaved(String name) {
            listener.onRecordingSaved(name, fsm.requestId());
        }
    }
}
