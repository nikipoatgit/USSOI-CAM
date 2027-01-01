package com.github.nikipo.ussoi.media.camera;

import android.content.Context;
import android.hardware.camera2.CameraManager;
import android.os.Handler;
import android.os.HandlerThread;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Role;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import ussoi.v1.AdjustCamera;
import ussoi.v1.Camera;
import ussoi.v1.CameraSettings;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * All cameras in use, with one {@link CameraEngine} for each. The stream and the recordings attach their outputs here;
 * a camera is open only while it has one. {@link CameraScheduler} decides which cameras must close for others.
 * Public methods may be called on any thread; the work runs on the camera thread, one change after the other, in the
 * order of the calls. Every callback arrives on the handler given to the constructor.
 */
public final class Cameras {
    /** How long Android may need to say that a camera which stopped was unplugged. */
    private static final long UNPLUG_NOTICE_MS = 1_000;

    /** Receives the result for several cameras. */
    public interface Results {
        /** @param failures why a camera does not run, by camera id. Empty when all of them run */
        void done(Map<String, Error> failures);
    }

    /** Hears about video that ends without a request. */
    public interface FaultListener {
        /**
         * The output's video has ended and it is no longer attached. {@link CameraCatalog#isConnected} says by now
         * whether its camera is there. The output may be an older one if a change was on its way: compare it.
         *
         * @param unplugged the camera was gone. It may be back already, and can be attached again then
         */
        void onCameraFault(Output output, Role role, Error error, boolean unplugged);
    }

    private final CameraManager manager;
    private final CameraCatalog catalog;
    private final Handler callbackHandler;
    private final FaultListener faults;
    private final Consumer<List<CameraSettings>> onSettings;
    private final HandlerThread thread = new HandlerThread("ussoi-camera");
    private final Handler handler;

    // Camera thread only.
    private final Map<String, CameraEngine> engines = new HashMap<>();
    private final CameraScheduler scheduler;

    /**
     * Starts the camera thread. Completions and faults arrive on {@code callbackHandler}.
     *
     * @param onSettings gets, there too, light and zoom of all cameras where they are not normal, after each change
     */
    public Cameras(Context context, CameraCatalog catalog, Handler callbackHandler, FaultListener faults,
                   Consumer<List<CameraSettings>> onSettings) {
        this.onSettings = onSettings;
        this.manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.catalog = catalog;
        this.callbackHandler = callbackHandler;
        this.faults = faults;
        thread.start();
        handler = new Handler(thread.getLooper());
        scheduler = new CameraScheduler(catalog, new Engines(), this::report);
    }

    /**
     * Adds an output to its camera, or replaces the one in the same role there. Done means that the camera runs with
     * it. If it fails, everything runs as before.
     * It is refused when a camera that records would have to close. One that only streams is closed, and its owner gets
     * a fault.
     *
     * @param requestId the request behind it, for the log
     */
    public void attach(Role role, Output output, String requestId, Completion completion) {
        change(role, Collections.singletonList(output), null, requestId, single(output, completion));
    }

    /**
     * Like {@link #attach(Role, Output, String, Completion)} for several cameras, each at most once. Those that work
     * keep running when others fail, so a caller that wants all or none must detach them.
     */
    public void attach(Role role, List<Output> outputs, String requestId, Results results) {
        change(role, outputs, null, requestId, results);
    }

    /**
     * Moves the stream to another camera. The old one has let go before the new one is asked for its surface, so both
     * outputs may give the same one. If it fails, the old output runs again.
     *
     * @param fromCameraId the camera of the old output. A different one than that of {@code output}
     */
    public void switchStream(String fromCameraId, Output output, String requestId, Completion completion) {
        change(Role.STREAM, Collections.singletonList(output), fromCameraId, requestId, single(output, completion));
    }

    /** Never fails: after {@code done} the camera no longer uses the surface of its output in this role. */
    public void detach(Role role, String cameraId, String requestId, Runnable done) {
        handler.post(() -> scheduler.detach(role, cameraId, requestId, () -> callbackHandler.post(done)));
    }

    /** Like {@link #detach} for every camera, also for those of attach calls that are still being carried out. */
    public void detachAll(Role role, String requestId, Runnable done) {
        handler.post(() -> scheduler.detachAll(role, requestId, () -> callbackHandler.post(done)));
    }

    /** Changes light or zoom of a running camera. Refused if the camera cannot do it. */
    public void adjust(AdjustCamera wanted, String requestId, Completion completion) {
        Camera camera = null;
        for (Camera each : catalog.cameras()) if (each.getCameraId().equals(wanted.getCameraId())) camera = each;
        float zoom = wanted.getZoom();
        if (camera == null || (wanted.getLight() && !camera.getHasLight())
                || (wanted.hasZoom() && !(zoom >= 1 && zoom <= camera.getMaxZoom()))) {
            completion.done(MediaException.error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This camera cannot do that."));
            return;
        }
        handler.post(() -> engine(wanted.getCameraId()).adjust(wanted, requestId,
                error -> callbackHandler.post(() -> completion.done(error))));
    }

    /** Reports light and zoom of all cameras. On the camera thread. */
    private void reportSettings() {
        List<CameraSettings> changed = new ArrayList<>();
        for (CameraEngine engine : engines.values()) if (engine.isAdjusted()) changed.add(engine.settings());
        callbackHandler.post(() -> onSettings.accept(changed));
    }

    /** Closes all cameras and ends the thread. Nothing may be attached or detached afterwards. */
    public void release() {
        handler.post(() -> engines.values().forEach(CameraEngine::closeDevice));
        thread.quitSafely();
    }

    private void change(Role role, List<Output> outputs, String from, String requestId, Results results) {
        handler.post(() -> scheduler.attach(role, outputs, from, requestId,
                failures -> callbackHandler.post(() -> results.done(failures))));
    }

    private static Results single(Output output, Completion completion) {
        return failures -> completion.done(failures.get(output.cameraId()));
    }

    /** A camera stopped by itself. An unplugged one looks the same as one that another app took. */
    private void onEngineFault(Output output, Role role, Error error) {
        catalog.refresh();
        if (!catalog.isExternal(output.cameraId()) || !catalog.isConnected(output.cameraId())) {
            endOutput(output, role, error, !catalog.isConnected(output.cameraId()));
            return;
        }
        Object connection = catalog.connection(output.cameraId());
        handler.postDelayed(() -> {
            catalog.refresh();
            endOutput(output, role, error, catalog.connection(output.cameraId()) != connection);
        }, UNPLUG_NOTICE_MS);
    }

    private void endOutput(Output output, Role role, Error error, boolean unplugged) {
        if (!scheduler.ended(output, role)) return;
        report(output, role, unplugged ? unplugged(output.cameraId()) : error, unplugged);
    }

    /** An output that the scheduler has ended. */
    private void report(Output output, Role role, Error error) {
        report(output, role, error, !catalog.isConnected(output.cameraId()));
    }

    private void report(Output output, Role role, Error error, boolean unplugged) {
        callbackHandler.post(() -> faults.onCameraFault(output, role, error, unplugged));
    }

    /** Says that the camera was unplugged, if that is the reason. {@code null} stays {@code null}. */
    private Error explain(String cameraId, Error error) {
        return error == null || catalog.isConnected(cameraId) ? error : unplugged(cameraId);
    }

    private Error unplugged(String cameraId) {
        return MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, catalog.label(cameraId) + " was unplugged.");
    }

    private CameraEngine engine(String cameraId) {
        return engines.computeIfAbsent(cameraId,
                id -> new CameraEngine(id, manager, catalog, handler, this::onEngineFault, this::reportSettings));
    }

    /** Passes the scheduler's decisions to the engines. */
    private final class Engines implements CameraScheduler.Engines {
        @Override
        public void open(String cameraId, String requestId, Completion completion) {
            engine(cameraId).open(requestId, explained(cameraId, completion));
        }

        @Override
        public void attach(Role role, Output output, String requestId, Completion completion) {
            engine(output.cameraId()).attach(role, output, requestId, explained(output.cameraId(), completion));
        }

        @Override
        public void detach(Role role, String cameraId, String requestId, Runnable done) {
            engine(cameraId).detach(role, requestId, done);
        }

        private Completion explained(String cameraId, Completion completion) {
            return error -> {
                if (error != null) catalog.refresh();
                completion.done(explain(cameraId, error));
            };
        }
    }
}
