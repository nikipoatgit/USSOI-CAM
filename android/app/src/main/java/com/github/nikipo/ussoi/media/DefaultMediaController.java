package com.github.nikipo.ussoi.media;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.Cameras;
import com.github.nikipo.ussoi.media.record.RecordingService;
import com.github.nikipo.ussoi.media.stream.PhoneHeat;
import com.github.nikipo.ussoi.media.stream.RtcRuntime;
import com.github.nikipo.ussoi.media.stream.StreamService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import ussoi.v1.Camera;
import ussoi.v1.CameraList;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.MultiCamera;
import ussoi.v1.Ok;
import ussoi.v1.RecordingState;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StreamState;
import ussoi.v1.VideoConfig;

/**
 * Joins the media parts and moves work between threads: calls come in on the control thread and run on the media
 * thread, and every callback goes back to the control thread.
 * The session creates one for each run of the service and ends it with {@link #shutdown}. It cannot be used again
 * after that.
 */
public final class DefaultMediaController implements MediaController {
    private final Handler control;
    private final Listener listener;
    private final HandlerThread mediaThread = new HandlerThread("ussoi-media");
    private final Handler media;
    private final CameraCatalog catalog;
    private final Cameras cameras;
    private final RtcRuntime rtc;
    private final StreamService stream;
    private final RecordingService recording;
    private final PhoneHeat heat;
    private final PictureTaker pictures;

    // Media thread only.
    /** Not empty from the first {@link #shutdown} on. New requests are refused then. */
    private final List<Runnable> shutdownCallbacks = new ArrayList<>();
    /** The camera and WebRTC are released, and the media thread is ending. */
    private boolean released;
    /** The cameras that recorded at the last report. */
    private Set<String> recordingCameras = Collections.emptySet();

    /**
     * Starts the media thread and reads the camera list in the background.
     * @param controlLooper the control thread, on which all callbacks run
     * @param recordingFolder gives the folder for a recording by its name; asked again for each file, because the user
     *     can change it
     * @param listener gets states, signals and events
     */
    public DefaultMediaController(Context appContext, Looper controlLooper,
                                  Function<String, DocumentFile> recordingFolder, Listener listener) {
        this.control = new Handler(controlLooper);
        this.listener = listener;
        mediaThread.start();
        media = new Handler(mediaThread.getLooper());
        catalog = new CameraCatalog(appContext);
        rtc = new RtcRuntime(appContext);
        cameras = new Cameras(appContext, catalog, media, this::onCameraFault,
                settings -> control.post(() -> listener.onCameraSettings(settings)));
        stream = new StreamService(appContext, media, catalog, cameras, rtc, this::recordingVideos, new StreamEvents());
        recording = new RecordingService(appContext, media, catalog, cameras, recordingFolder, stream::videoBeside,
                new RecordingEvents());
        heat = new PhoneHeat(appContext, media, stream);
        pictures = new PictureTaker(appContext, media, catalog, cameras);
        media.post(() -> {
            reportCameras(); // also fills the cache before anybody waits for it
            // Not on the caller's thread, which would wait here until the list is read.
            catalog.watch(media, this::onCamerasChanged, stream::onCameraFree);
        });
    }

    @Override
    public List<Camera> cameras() {
        return catalog.cameras();
    }

    @Override
    public MultiCamera multiCamera() {
        return catalog.multiCamera();
    }

    @Override
    public void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers,
                            Reply reply) {
        run(requestId, "START_STREAM", reply,
                completion -> stream.start(peerId, requestId, command, iceServers, completion));
    }

    @Override
    public void handle(String requestId, String peerId, Request request, Reply reply) {
        run(requestId, request.getCommandCase().name(), reply,
                completion -> dispatch(requestId, peerId, request, completion));
    }

    /**
     * Runs a request on the media thread and makes sure that it gets exactly one answer, also after an unexpected
     * failure or during a shutdown.
     * @param name the command, for the log
     * @param work must call its completion when it is done
     */
    private void run(String requestId, String name, Reply reply, Consumer<Completion> work) {
        AtomicBoolean answered = new AtomicBoolean();
        Completion completion = error -> {
            if (answered.compareAndSet(false, true)) control.post(() -> reply.send(response(error)));
        };
        boolean accepted = media.post(() -> {
            if (!shutdownCallbacks.isEmpty()) {
                completion.done(shuttingDown());
                return;
            }
            try {
                work.accept(completion);
            } catch (RuntimeException e) {
                MediaLog.e("media", requestId, "Unexpected failure in " + name, e);
                completion.done(MediaException.error(ErrorCode.ERROR_CODE_INTERNAL,
                        "The phone hit an unexpected problem. Its log has the details."));
            }
        });
        if (!accepted) completion.done(shuttingDown());
    }

    @Override
    public void takePicture(String requestId, String cameraId, int longSide, PictureReply reply) {
        boolean accepted = media.post(() -> {
            if (!shutdownCallbacks.isEmpty()) control.post(() -> reply.send(null, shuttingDown()));
            else pictures.take(requestId, cameraId, longSide, (jpeg, error) -> control.post(() -> reply.send(jpeg, error)));
        });
        if (!accepted) control.post(() -> reply.send(null, shuttingDown()));
    }

    @Override
    public void onSignal(String peerId, Signal signal) {
        media.post(() -> stream.onSignal(peerId, signal));
    }

    @Override
    public void onPeerDisconnected(String peerId) {
        media.post(() -> stream.onPeerDisconnected(peerId));
    }

    @Override
    public void setVideoShare(int percent) {
        media.post(() -> stream.setVideoShare(percent));
    }

    @Override
    public void shutdown(Runnable done) {
        boolean accepted = media.post(() -> {
            if (released) {
                control.post(done);
                return;
            }
            shutdownCallbacks.add(done);
            pictures.cancel();
            stream.shutdown();
            recording.shutdown();
            finishShutdownWhenIdle();
        });
        if (!accepted) control.post(done);
    }

    /** Passes a request to the stream or the recording. Media thread. */
    private void dispatch(String requestId, String peerId, Request request, Completion completion) {
        switch (request.getCommandCase()) {
            case STOP_STREAM:
                stream.stop(peerId, requestId, completion);
                break;
            case UPDATE_STREAM:
                stream.update(peerId, requestId, request.getUpdateStream(), completion);
                break;
            case START_RECORDING:
                recording.start(requestId, request.getStartRecording(), completion);
                break;
            case STOP_RECORDING:
                recording.stop(requestId, request.getStopRecording().getCameraIdsList(), completion);
                break;
            case ADJUST_CAMERA:
                cameras.adjust(request.getAdjustCamera(), requestId, completion);
                break;
            default:
                completion.done(MediaException.error(ErrorCode.ERROR_CODE_UNSUPPORTED,
                        "The phone does not know this video command."));
        }
    }

    /** A method, because the stream service is created before the recording service it asks. */
    private Map<String, VideoConfig> recordingVideos() {
        return recording.activeVideos();
    }

    /** Sends the camera list. Media thread, because reading it for the first time is slow. */
    private void reportCameras() {
        CameraList list = CameraList.newBuilder().addAllCameras(catalog.allCameras()).build();
        MultiCamera limits = catalog.multiCamera();
        if (limits != null) control.post(() -> listener.onCameraList(list, limits));
    }

    /** A camera was plugged in or out. The view and the recordings that miss it go on by themselves. */
    private void onCamerasChanged() {
        if (released) return;
        reportCameras();
        stream.refreshCameras();
        recording.onCamerasChanged();
    }

    /** Tells the stream or the recording that a camera no longer delivers its video. */
    private void onCameraFault(CameraEngine.Output output, CameraEngine.Role role, Error error, boolean unplugged) {
        if (role == CameraEngine.Role.PICTURE) {
            pictures.onCameraFault(output, error);
            return;
        }
        if (role == CameraEngine.Role.RECORDING) {
            recording.onCameraFault(output, error, unplugged);
            return;
        }
        stream.onCameraFault(output, error);
        if (unplugged) stream.refreshCameras(); // it may be back already
    }

    /** Posted, so the state machine that just became idle first finishes its own work. */
    private void checkShutdown() {
        if (!shutdownCallbacks.isEmpty()) media.post(this::finishShutdownWhenIdle);
    }

    /** Releases everything and ends the media thread, once neither a stream nor a recording is open. */
    private void finishShutdownWhenIdle() {
        if (released || !stream.isIdle() || !recording.isIdle()) return;
        released = true;
        heat.close();
        catalog.close();
        cameras.release();
        rtc.release();
        for (Runnable done : shutdownCallbacks) control.post(done);
        mediaThread.quitSafely();
        MediaLog.i("media", "", "shut down");
    }

    /** Sends an event for the log that operators read. The message must not hold secrets. */
    private void emit(DeviceEvent.Level level, String component, String message, String requestId) {
        DeviceEvent event = DeviceEvent.newBuilder().setTimestampMs(System.currentTimeMillis()).setLevel(level)
                .setComponent(component).setMessage(message).setRequestId(requestId).build();
        control.post(() -> listener.onEvent(event));
    }

    /** @param error {@code null} gives an {@code Ok} */
    private static Response response(Error error) {
        return error == null
                ? Response.newBuilder().setOk(Ok.getDefaultInstance()).build()
                : Response.newBuilder().setError(error).build();
    }

    private static Error shuttingDown() {
        return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The phone's service is shutting down.");
    }

    /** Passes what the stream reports to the control thread. */
    private final class StreamEvents implements StreamService.Listener {
        @Override
        public void onStreamState(StreamState state) {
            control.post(() -> listener.onStreamState(state));
            checkShutdown();
        }

        @Override
        public void onLocalSignal(String peerId, Signal signal) {
            control.post(() -> listener.onSignal(peerId, signal));
        }

        @Override
        public void onStreamFailed(Error error, String requestId) {
            emit(DeviceEvent.Level.LEVEL_ERROR, "stream", error.getMessage(), requestId);
        }

        @Override
        public void onCameraFailed(Error error, String requestId) {
            emit(DeviceEvent.Level.LEVEL_WARN, "camera", error.getMessage(), requestId);
        }
    }

    /** Passes what the recording reports to the control thread. */
    private final class RecordingEvents implements RecordingService.Listener {
        @Override
        public void onRecordingState(RecordingState sum, List<CameraRecordingState> states) {
            List<CameraRecordingState> shown = catalog.multiCamera() == null ? Collections.emptyList() : states;
            control.post(() -> listener.onRecordingState(sum, shown));
            Set<String> before = recordingCameras;
            recordingCameras = new HashSet<>(recording.activeVideos().keySet());
            if (!recordingCameras.containsAll(before)) stream.refreshCameras(); // a camera may be free again
            else if (!before.containsAll(recordingCameras)) stream.renewCameraMessages();
            checkShutdown();
        }

        @Override
        public void onRecordingFailed(Error error, String requestId) {
            emit(DeviceEvent.Level.LEVEL_ERROR, "recording", error.getMessage(), requestId);
        }

        @Override
        public void onRecordingNote(String message, String requestId) {
            emit(DeviceEvent.Level.LEVEL_INFO, "recording", message, requestId);
        }
    }
}
