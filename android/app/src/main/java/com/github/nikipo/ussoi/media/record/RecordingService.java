package com.github.nikipo.ussoi.media.record;

import android.content.Context;
import android.os.Handler;
import android.view.Surface;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaPermissions;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraInfo;
import com.github.nikipo.ussoi.media.camera.CameraPlan;
import com.github.nikipo.ussoi.media.camera.Cameras;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import ussoi.v1.Camera;
import ussoi.v1.CameraRecording;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.MultiCamera;
import ussoi.v1.RecordingState;
import ussoi.v1.StartRecording;
import ussoi.v1.VideoConfig;

/**
 * Carries out recording requests. Each camera has a recording of its own, with a {@link RecordingFsm} that decides and
 * a {@link RecordingFile} that writes. One request starts all its cameras or none.
 * {@code DefaultMediaController} makes one for each session. Everything runs on the media thread.
 */
public final class RecordingService {

    /** What the rest of the app hears about recordings. Called on the media thread. */
    public interface Listener {
        /**
         * The complete new state, after every change.
         *
         * @param sum     all recordings as one, for pages that know only one
         * @param cameras one for each camera that records, waits or has failed
         */
        void onRecordingState(RecordingState sum, List<CameraRecordingState> cameras);

        /** A recording has ended with an error. {@code requestId} is the request that started it. */
        void onRecordingFailed(Error error, String requestId);

        /** Something worth to know, such as a saved file. Long recordings have several. */
        void onRecordingNote(String message, String requestId);
    }

    /** The cameras and files behind the recordings. Tests put a fake here. */
    interface Devices {
        /** Refuses if Android does not allow camera or, for sound, microphone. */
        void requirePermission(boolean audio) throws MediaException;

        /** Makes the writer for one camera, without opening anything yet. */
        RecordingFile file(RecordingFileName name, VideoConfig video, boolean audio, RecordingFile.Listener listener);

        /** See {@link Cameras#attach(CameraEngine.Role, List, String, Cameras.Results)}. */
        void attach(List<CameraEngine.Output> outputs, String requestId, Cameras.Results results);

        /** See {@link Cameras#detach}. */
        void detach(String cameraId, String requestId, Runnable done);
    }

    private final CameraInfo cameras;
    private final Devices devices;
    private final UnaryOperator<VideoConfig> streamBeside;
    private final Listener listener;
    /** By camera id. A recording that is off is not in it. */
    private final Map<String, Recording> recordings = new LinkedHashMap<>();

    /**
     * @param media        handler of the media thread
     * @param folder       gives the folder of a recording by its name, or {@code null} if it cannot be used; asked on
     *                     the recorder thread
     * @param streamBeside gives what the stream needs beside this recording, or {@code null}
     */
    public RecordingService(Context context, Handler media, CameraInfo info, Cameras cameras,
                            Function<String, DocumentFile> folder, UnaryOperator<VideoConfig> streamBeside,
                            Listener listener) {
        this(info, new Devices() {
            @Override
            public void requirePermission(boolean audio) throws MediaException {
                MediaPermissions.require(context, audio);
            }

            @Override
            public RecordingFile file(RecordingFileName name, VideoConfig video, boolean audio,
                                      RecordingFile.Listener events) {
                return new Recorder(context, folder, name, video, audio, media, events);
            }

            @Override
            public void attach(List<CameraEngine.Output> outputs, String requestId, Cameras.Results results) {
                cameras.attach(CameraEngine.Role.RECORDING, outputs, requestId, results);
            }

            @Override
            public void detach(String cameraId, String requestId, Runnable done) {
                cameras.detach(CameraEngine.Role.RECORDING, cameraId, requestId, done);
            }
        }, streamBeside, listener);
    }

    RecordingService(CameraInfo cameras, Devices devices, UnaryOperator<VideoConfig> streamBeside, Listener listener) {
        this.cameras = cameras;
        this.devices = devices;
        this.streamBeside = streamBeside;
        this.listener = listener;
    }

    /** What is being recorded by camera id, also while it starts, stops or waits for its camera. */
    public Map<String, VideoConfig> activeVideos() {
        Map<String, VideoConfig> videos = new LinkedHashMap<>();
        for (Recording each : recordings.values()) if (each.isOpen()) videos.put(each.cameraId, each.video);
        return videos;
    }

    /** Whether nothing is open, so that the session may end. */
    public boolean isIdle() {
        return activeVideos().isEmpty();
    }

    /**
     * Checks the request, then starts all its cameras or none. The reply comes when all of them record, or with the
     * reason why not. A bitrate that is not set gets a default.
     */
    public void start(String requestId, StartRecording command, Completion reply) {
        List<Recording> starting;
        try {
            starting = check(command);
        } catch (MediaException e) {
            reply.done(e.toProto());
            return;
        }
        Group group = new Group(starting, requestId, reply);
        for (Recording each : starting) {
            if (group.ended) return;
            recordings.put(each.cameraId, each);
            each.group = group;
            each.fsm.start(requestId, group::answered);
        }
    }

    /**
     * Stops recordings, and forgets failed ones. The reply comes when their files are closed. A camera that does not
     * record is no error.
     *
     * @param cameraIds empty for all
     */
    public void stop(String requestId, Collection<String> cameraIds, Completion reply) {
        for (String id : cameraIds) {
            if (cameras.find(id) == null) {
                reply.done(noSuchCamera().toProto());
                return;
            }
        }
        List<Recording> stopping = new ArrayList<>(recordings.values());
        if (!cameraIds.isEmpty()) stopping.removeIf(each -> !cameraIds.contains(each.cameraId));
        if (stopping.isEmpty()) {
            reply.done(null);
            return;
        }
        List<Error> results = new ArrayList<>();
        for (Recording each : stopping) {
            each.fsm.stop(requestId, error -> {
                results.add(error);
                if (results.size() < stopping.size()) return;
                results.removeAll(Collections.singleton(null));
                reply.done(results.isEmpty() ? null : results.get(0));
            });
        }
    }

    /** Ends all recordings with the session. {@link #isIdle} is true once their files are closed. */
    public void shutdown() {
        for (Recording each : new ArrayList<>(recordings.values())) each.fsm.cancel("shutdown");
    }

    /**
     * The camera no longer delivers frames to this output.
     *
     * @param unplugged the recording waits for it, and goes on at once if it is back already
     */
    public void onCameraFault(CameraEngine.Output output, Error error, boolean unplugged) {
        Recording recording = recordings.get(output.cameraId());
        if (recording == null || recording.output != output) return;
        if (unplugged) recording.fsm.cameraLost(error);
        else recording.cameraFailed(error);
    }

    /** Cameras were plugged in or out. Recordings whose camera is back go on in a new file. */
    public void onCamerasChanged() {
        for (Recording each : new ArrayList<>(recordings.values())) each.resumeIfBack();
    }

    /** Refuses what cannot work before anything is opened. Returns the recordings, not started yet. */
    private List<Recording> check(StartRecording command) throws MediaException {
        boolean several = command.getCamerasCount() > 0;
        List<CameraRecording> wanted = several ? command.getCamerasList()
                : Collections.singletonList(CameraRecording.newBuilder().setVideo(command.getVideo())
                .setAudio(command.getAudio()).build());
        List<String> ids = new ArrayList<>();
        int withSound = 0;
        for (CameraRecording each : wanted) {
            ids.add(each.getVideo().getCameraId());
            if (cameras.find(each.getVideo().getCameraId()) == null) throw noSuchCamera();
            if (each.getAudio()) withSound++;
        }
        if (new HashSet<>(ids).size() < ids.size()) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "A camera can be recorded only once at a time.");
        }
        if (withSound > 1) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                    "Only one recording at a time can have sound.");
        }
        requireRoom(ids, withSound > 0);
        String folder = folder();
        List<Recording> result = new ArrayList<>();
        for (CameraRecording each : wanted) {
            VideoConfig video = Bitrates.withRecordingDefault(each.getVideo());
            devices.requirePermission(each.getAudio());
            String label = cameras.label(video.getCameraId());
            try {
                Bitrates.requireValid(video.getBitrateBps());
                CameraPlan.resolve(streamBeside.apply(video), video, cameras);
            } catch (MediaException e) {
                if (wanted.size() == 1) throw e;
                throw new MediaException(e.toProto().getCode(), label + ": " + e.getMessage());
            }
            if (!cameras.isConnected(video.getCameraId())) {
                throw new MediaException(ErrorCode.ERROR_CODE_CAMERA_ERROR, label + " is not connected.");
            }
            result.add(new Recording(video, each.getAudio(), new RecordingFileName(folder, label)));
        }
        return result;
    }

    /** The folder for recordings that start now: that of the ones that run, so that they stay together, or a new one. */
    private String folder() {
        for (Recording each : recordings.values()) {
            if (each.isOpen() && each.fsm.state() != RecordingFsm.State.STOPPING) return each.name.folder();
        }
        return RecordingFileName.folderFor(new Date());
    }

    /** Refuses cameras that do not fit beside the recordings that run. */
    private void requireRoom(List<String> ids, boolean withSound) throws MediaException {
        Map<String, VideoConfig> active = activeVideos();
        for (String id : ids) {
            Recording running = recordings.get(id);
            Error refusal = running == null ? null : running.fsm.refusal();
            if (refusal == null) continue;
            throw new MediaException(refusal.getCode(), refusal.getCode() == ErrorCode.ERROR_CODE_INVALID_STATE
                    ? cameras.label(id) + " is already recording." : refusal.getMessage());
        }
        MultiCamera limits = cameras.multiCamera();
        int max = limits == null ? 1 : limits.getMaxRecordings();
        if (active.size() + ids.size() > max) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED, max == 1
                    ? "This phone records only one camera at a time."
                    : "This phone records at most " + max + " cameras at the same time.");
        }
        for (String id : active.keySet()) {
            if (withSound && recordings.get(id).audio) {
                throw new MediaException(ErrorCode.ERROR_CODE_INVALID_STATE, "Another recording already has the sound.");
            }
        }
        cameras.requireTogether(ids, active.keySet());
    }

    private static MediaException noSuchCamera() {
        return new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This phone does not have that camera.");
    }

    /** Gives the new state to the listener, with the cameras in the order of the camera list. */
    private void publish() {
        List<CameraRecordingState> states = new ArrayList<>();
        for (Camera camera : cameras.allCameras()) {
            Recording recording = recordings.get(camera.getCameraId());
            if (recording != null && recording.fsm.state() != RecordingFsm.State.OFF) states.add(recording.snapshot());
        }
        listener.onRecordingState(sum(states), states);
    }

    /** All recordings as one: active while one is, with the video of the first and the earliest start. */
    static RecordingState sum(List<CameraRecordingState> cameras) {
        RecordingState.Phase[] order = {RecordingState.Phase.PHASE_ON, RecordingState.Phase.PHASE_STARTING,
                RecordingState.Phase.PHASE_STOPPING};
        RecordingState.Builder sum = null;
        RecordingState failed = null;
        int phase = order.length;
        for (CameraRecordingState each : cameras) {
            RecordingState state = each.getState();
            if (state.getPhase() == RecordingState.Phase.PHASE_FAILED) {
                if (failed == null) failed = state;
                continue;
            }
            if (sum == null) sum = state.toBuilder();
            for (int i = 0; i < phase; i++) if (order[i] == state.getPhase()) phase = i;
            long startedAtMs = state.getStartedAtMs();
            if (startedAtMs != 0 && (sum.getStartedAtMs() == 0 || startedAtMs < sum.getStartedAtMs())) {
                sum.setStartedAtMs(startedAtMs);
            }
        }
        if (sum != null) return sum.setPhase(order[phase]).build();
        return failed != null ? failed : RecordingState.newBuilder().setPhase(RecordingState.Phase.PHASE_OFF).build();
    }

    private static RecordingState.Phase phase(RecordingFsm.State state) {
        switch (state) {
            case STARTING:
                return RecordingState.Phase.PHASE_STARTING;
            case ON:
            case WAITING:
                return RecordingState.Phase.PHASE_ON;
            case STOPPING:
                return RecordingState.Phase.PHASE_STOPPING;
            case FAILED:
                return RecordingState.Phase.PHASE_FAILED;
            default:
                return RecordingState.Phase.PHASE_OFF;
        }
    }

    /**
     * Recordings that begin together: first all files are prepared, then all cameras attached, then all recorders
     * started. A camera that comes back later begins in a group of its own.
     */
    private final class Group {
        final List<Recording> members;
        final String requestId;
        final Completion reply;
        /** How many members have done the current step. */
        int ready;
        /** How many members record. */
        int running;
        /** The request is answered with an error, and all members end. */
        boolean ended;

        Group(List<Recording> members, String requestId, Completion reply) {
            this.members = members;
            this.requestId = requestId;
            this.reply = reply;
        }

        /** One member has done its step. When it was the last one, the next step begins for all. */
        private void stepDone(Runnable next) {
            if (++ready < members.size()) return;
            ready = 0;
            next.run();
        }

        void prepared() {
            stepDone(() -> {
                List<CameraEngine.Output> outputs = new ArrayList<>();
                for (Recording each : members) outputs.add(each.output);
                devices.attach(outputs, requestId, this::attached);
            });
        }

        private void attached(Map<String, Error> failures) {
            for (Recording each : members) if (!each.isStarting(this)) return; // it ended meanwhile
            for (Recording each : members) {
                Error error = failures.get(each.cameraId);
                if (error == null) continue;
                each.cameraFailed(error); // the first one ends the others too
                return;
            }
            for (Recording each : members) each.startWriting();
        }

        void writing() {
            stepDone(() -> {
                long now = System.currentTimeMillis();
                for (Recording each : members) each.startedAtMs = now;
                for (Recording each : members) each.fsm.opened();
            });
        }

        /** The answer to the start of one member. */
        void answered(Error error) {
            if (ended) return;
            if (error == null) {
                if (++running == members.size()) reply.done(null);
                return;
            }
            ended = true;
            reply.done(error);
            for (Recording each : members) each.fsm.cancel("another camera could not start");
        }
    }

    /** The recording of one camera, from its start until it is off. It opens and closes what its states need. */
    private final class Recording implements RecordingFsm.Actions {
        final String cameraId;
        final VideoConfig video;
        final boolean audio;
        final RecordingFileName name;
        final RecordingFsm fsm = new RecordingFsm(this);
        Group group;
        /** {@code null} while no file is open. A result for another one is late and is ignored. */
        RecordingFile file;
        /** What the camera writes to, or {@code null}. */
        CameraEngine.Output output;
        /** Time of day in milliseconds when the current file began, or 0 until it runs for the first time. */
        long startedAtMs;

        Recording(VideoConfig video, boolean audio, RecordingFileName name) {
            this.cameraId = video.getCameraId();
            this.video = video;
            this.audio = audio;
            this.name = name;
        }

        boolean isOpen() {
            return fsm.state() != RecordingFsm.State.OFF && fsm.state() != RecordingFsm.State.FAILED;
        }

        boolean isStarting(Group with) {
            return group == with && fsm.state() == RecordingFsm.State.STARTING;
        }

        @Override
        public void open() {
            FileEvents events = new FileEvents();
            RecordingFile mine = devices.file(name, video, audio, events);
            events.file = mine;
            file = mine;
            mine.prepare((surface, error) -> {
                if (file != mine) return;
                if (error != null) {
                    fsm.fail(error);
                    return;
                }
                output = outputTo(surface);
                group.prepared();
            });
        }

        private CameraEngine.Output outputTo(Surface surface) {
            return new CameraEngine.Output(video, true) {
                @Override
                protected Surface surface(CameraPlan plan, boolean direct) {
                    return surface;
                }
            };
        }

        void startWriting() {
            RecordingFile mine = file;
            if (mine == null) return; // another member failed at once
            mine.start(error -> {
                if (file != mine) return;
                if (error != null) fsm.fail(error);
                else group.writing();
            });
        }

        /** The camera does not run, or not any more. */
        void cameraFailed(Error error) {
            if (cameras.isConnected(cameraId)) fsm.fail(error);
            else fsm.cameraLost(error);
        }

        void resumeIfBack() {
            if (fsm.state() != RecordingFsm.State.WAITING || !cameras.isConnected(cameraId)) return;
            group = new Group(Collections.singletonList(this), fsm.requestId(), error -> { });
            fsm.resume();
        }

        @Override
        public void close() {
            RecordingFile closing = file;
            file = null;
            output = null;
            devices.detach(cameraId, fsm.requestId(), () -> closing.finish(error -> {
                fsm.closed(error);
                resumeIfBack(); // the camera may have come back meanwhile
            }));
        }

        @Override
        public void onStateChanged() {
            if (fsm.state() == RecordingFsm.State.OFF) recordings.remove(cameraId, this);
            publish();
            if (fsm.state() == RecordingFsm.State.FAILED) listener.onRecordingFailed(fsm.error(), fsm.requestId());
            if (fsm.state() == RecordingFsm.State.WAITING) {
                listener.onRecordingNote(cameras.label(cameraId)
                        + " was unplugged. Its recording goes on when it is back.", fsm.requestId());
            }
        }

        CameraRecordingState snapshot() {
            RecordingState.Builder state = RecordingState.newBuilder().setPhase(phase(fsm.state()))
                    .setVideo(video).setStartedAtMs(startedAtMs);
            if (fsm.error() != null) state.setError(fsm.error());
            return CameraRecordingState.newBuilder().setCameraId(cameraId).setState(state)
                    .setWaitingForCamera(fsm.state() == RecordingFsm.State.WAITING).build();
        }

        /** Passes on what one file reports by itself. */
        private final class FileEvents implements RecordingFile.Listener {
            RecordingFile file;

            @Override
            public void onRecorderFault(Error error) {
                if (Recording.this.file == file) fsm.fail(error);
            }

            @Override
            public void onFileSaved(String name) {
                listener.onRecordingNote("Saved " + name, fsm.requestId());
            }
        }
    }
}
