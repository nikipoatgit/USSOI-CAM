package com.github.nikipo.ussoi.media.record;

import android.content.Context;
import android.os.Handler;
import android.view.Surface;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.Permissions;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import java.util.function.Supplier;

import ussoi.v1.Error;
import ussoi.v1.RecordingState;
import ussoi.v1.StartRecording;
import ussoi.v1.VideoConfig;

/** Carries out recording requests: the state machine decides, this class drives recorder and camera. */
public final class RecordingService {

    public interface Listener {
        void onRecordingState(RecordingState state);

        void onRecordingFailed(Error error, String requestId);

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

    private Recorder recorder;
    private VideoConfig video = VideoConfig.getDefaultInstance();
    private boolean audio;
    private String mode = "";
    private long startedAtMs;

    /** @param streamVideo what is being streamed, or null */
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

    /** What is being recorded, or null. */
    public VideoConfig activeVideo() {
        return isIdle() ? null : video;
    }

    public boolean isIdle() {
        return fsm.state() == RecordingFsm.State.OFF || fsm.state() == RecordingFsm.State.FAILED;
    }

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
        mode = RecordingName.mode(command.getMode(), plan.highSpeed);
        startedAtMs = 0;
        fsm.start(requestId, reply);
    }

    public void stop(String requestId, Completion reply) {
        fsm.stop(requestId, reply);
    }

    public void shutdown() {
        fsm.shutdown();
    }

    public void onCameraFault(Error error) {
        fsm.fail(error);
    }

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
        Permissions.require(context, command.getAudio());
        return CameraPlan.resolve(streamVideo.get(), resolved, catalog);
    }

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
