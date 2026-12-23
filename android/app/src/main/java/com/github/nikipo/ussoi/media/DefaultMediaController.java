package com.github.nikipo.ussoi.media;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.record.RecordingService;
import com.github.nikipo.ussoi.media.stream.RtcRuntime;
import com.github.nikipo.ussoi.media.stream.StreamService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import ussoi.v1.Camera;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Ok;
import ussoi.v1.RecordingState;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StreamState;
import ussoi.v1.VideoConfig;

/**
 * Joins the media parts and moves work between threads: calls come in on the control thread and run on
 * the media thread, and every callback goes back to the control thread.
 */
public final class DefaultMediaController implements MediaController {
    private final Handler control;
    private final Listener listener;
    private final HandlerThread mediaThread = new HandlerThread("ussoi-media");
    private final Handler media;
    private final CameraCatalog catalog;
    private final CameraEngine camera;
    private final RtcRuntime rtc;
    private final StreamService stream;
    private final RecordingService recording;

    // Media thread only.
    private final List<Runnable> shutdownCallbacks = new ArrayList<>();
    private boolean released;

    public DefaultMediaController(Context appContext, Looper controlLooper,
                                  Supplier<DocumentFile> videosFolder, Listener listener) {
        this.control = new Handler(controlLooper);
        this.listener = listener;
        mediaThread.start();
        media = new Handler(mediaThread.getLooper());
        catalog = new CameraCatalog(appContext);
        rtc = new RtcRuntime(appContext);
        camera = new CameraEngine(appContext, catalog, media, this::onCameraFault);
        stream = new StreamService(appContext, media, catalog, camera, rtc, this::recordingVideo, new StreamEvents());
        recording = new RecordingService(appContext, media, catalog, camera, videosFolder, stream::activeVideo,
                new RecordingEvents());
        media.post(catalog::cameras); // fills the cache before anybody waits for it
    }

    @Override
    public List<Camera> cameras() {
        return catalog.cameras();
    }

    @Override
    public void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers,
                            Reply reply) {
        run(requestId, "START_STREAM", reply,
                completion -> stream.start(peerId, requestId, command, iceServers, completion));
    }

    @Override
    public void handle(String requestId, String peerId, Request request, Reply reply) {
        run(requestId, request.getCmdCase().name(), reply,
                completion -> dispatch(requestId, peerId, request, completion));
    }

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
    public void onSignal(String peerId, Signal signal) {
        media.post(() -> stream.onSignal(peerId, signal));
    }

    @Override
    public void onPeerGone(String peerId) {
        media.post(() -> stream.onPeerGone(peerId));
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
            stream.shutdown();
            recording.shutdown();
            finishShutdownWhenIdle();
        });
        if (!accepted) control.post(done);
    }

    private void dispatch(String requestId, String peerId, Request request, Completion completion) {
        switch (request.getCmdCase()) {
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
                recording.stop(requestId, completion);
                break;
            default:
                completion.done(MediaException.error(ErrorCode.ERROR_CODE_UNSUPPORTED,
                        "The phone does not know this video command."));
        }
    }

    private VideoConfig recordingVideo() {
        return recording.activeVideo();
    }

    private void onCameraFault(CameraEngine.Role role, Error error) {
        if (role == CameraEngine.Role.STREAM) stream.onCameraFault(error);
        else recording.onCameraFault(error);
    }

    /** Posted, so the state machine that just became idle first finishes its own work. */
    private void checkShutdown() {
        if (!shutdownCallbacks.isEmpty()) media.post(this::finishShutdownWhenIdle);
    }

    private void finishShutdownWhenIdle() {
        if (released || !stream.isIdle() || !recording.isIdle()) return;
        released = true;
        camera.release();
        rtc.release();
        for (Runnable done : shutdownCallbacks) control.post(done);
        mediaThread.quitSafely();
        MediaLog.i("media", "", "shut down");
    }

    private void emit(DeviceEvent.Level level, String component, String message, String requestId) {
        DeviceEvent event = DeviceEvent.newBuilder().setAtMs(System.currentTimeMillis()).setLevel(level)
                .setComponent(component).setMessage(message).setRequestId(requestId).build();
        control.post(() -> listener.onEvent(event));
    }

    private static Response response(Error error) {
        return error == null
                ? Response.newBuilder().setOk(Ok.getDefaultInstance()).build()
                : Response.newBuilder().setError(error).build();
    }

    private static Error shuttingDown() {
        return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The phone's service is shutting down.");
    }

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
    }

    private final class RecordingEvents implements RecordingService.Listener {
        @Override
        public void onRecordingState(RecordingState state) {
            control.post(() -> listener.onRecordingState(state));
            checkShutdown();
        }

        @Override
        public void onRecordingFailed(Error error, String requestId) {
            emit(DeviceEvent.Level.LEVEL_ERROR, "recording", error.getMessage(), requestId);
        }

        @Override
        public void onRecordingSaved(String fileName, String requestId) {
            emit(DeviceEvent.Level.LEVEL_INFO, "recording", "Saved " + fileName, requestId);
        }
    }
}
