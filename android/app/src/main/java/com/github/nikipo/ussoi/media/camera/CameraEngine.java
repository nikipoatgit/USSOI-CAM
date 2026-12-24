package com.github.nikipo.ussoi.media.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.view.Surface;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * The only class that opens or configures a camera. Callers say which outputs they want and the engine
 * reconfigures, one change at a time. A change that fails is reported at once, because the server waits only 10 s,
 * and then rolled back, so it does not cost the other output its video.
 * Public methods may be called on any thread; the work runs on the engine's own thread. The camera is open only while
 * there is an output.
 */
public final class CameraEngine {
    private static final String COMPONENT = "camera";
    /** Limit for opening, configuring and starting together. */
    private static final long CONFIGURE_TIMEOUT_MS = 5_000;

    /** Who uses the frames. There is at most one output for each. */
    public enum Role {STREAM, RECORDING}

    /** Hears about video that ends without a request. */
    public interface FaultListener {
        /** The output's video has ended and it is no longer attached. */
        void onCameraFault(Role role, Error error);
    }

    /** One consumer of camera frames. The stream and the recording each make their own. Use it for one attach only. */
    public abstract static class Output {
        final VideoConfig video;
        /** The camera writes straight into an encoder. Once a texture is needed it stays that way. */
        private boolean direct;
        /** The open camera was set up to write into the encoder, and lets go of it only when it closes. */
        private boolean cameraHoldsEncoder;

        /**
         * @param video            camera, size and rate this output wants
         * @param directWhenAlone whether the camera may write straight into the encoder while this is the only output
         */
        protected Output(VideoConfig video, boolean directWhenAlone) {
            this.video = video;
            this.direct = directWhenAlone;
        }

        /**
         * Gives the surface the camera writes to.
         * Runs on the camera thread, when the camera no longer writes to a surface of the other kind.
         *
         * @param plan   how the camera will run, with the buffer size of the stream
         * @param direct true for the encoder's own surface, false for one that is read as a texture
         */
        protected abstract Surface surface(CameraPlan plan, boolean direct) throws MediaException;
    }

    /** One request to attach or detach. {@code output} is {@code null} for a detach. */
    private static final class Change {
        final Role role;
        final Output output;
        final String requestId;
        final Completion completion;

        Change(Role role, Output output, String requestId, Completion completion) {
            this.role = role;
            this.output = output;
            this.requestId = requestId;
            this.completion = completion;
        }
    }

    /** One run of open, configure, start. Late camera callbacks of an older attempt are ignored. */
    private final class Attempt {
        final CameraPlan plan;
        final Map<Role, Output> outputs;
        final Completion completion;
        final Runnable timeout = () -> fail("The camera did not respond in time.", null);

        Attempt(CameraPlan plan, Map<Role, Output> outputs, Completion completion) {
            this.plan = plan;
            this.outputs = outputs;
            this.completion = completion;
        }

        boolean isCurrent() {
            return attempt == this;
        }

        void succeed() {
            finish(null);
        }

        /** Closes the camera and reports the message, which the operator reads. {@code cause} is for the log only. */
        void fail(String message, Exception cause) {
            if (!isCurrent()) return;
            MediaLog.w(COMPONENT, requestId, message, cause);
            closeDevice();
            finish(MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, message));
        }

        private void finish(Error error) {
            if (!isCurrent()) return;
            handler.removeCallbacks(timeout);
            attempt = null;
            completion.done(error);
        }
    }

    private final CameraManager manager;
    private final CameraCatalog catalog;
    private final Handler callbackHandler;
    private final FaultListener faults;
    private final HandlerThread thread = new HandlerThread("ussoi-camera");
    private final Handler handler;

    // Everything below belongs to the camera thread.
    private final ArrayDeque<Change> changes = new ArrayDeque<>();
    /** The outputs of the last change that worked. */
    private Map<Role, Output> active = new EnumMap<>(Role.class);
    /** A change is being carried out, so the next one waits in {@link #changes}. */
    private boolean changing;
    /** The attempt that runs, or {@code null} when none does. */
    private Attempt attempt;
    private CameraDevice device;
    private CameraCaptureSession session;
    private String requestId = "";

    /** Completions and faults arrive on {@code callbackHandler}. */
    public CameraEngine(Context context, CameraCatalog catalog, Handler callbackHandler, FaultListener faults) {
        this.manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.catalog = catalog;
        this.callbackHandler = callbackHandler;
        this.faults = faults;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    /**
     * Adds the output, or replaces the one in the same role. Done means the camera is running with it.
     * If it fails, the outputs from before are restored.
     *
     * @param requestId the request behind it, for the log
     */
    public void attach(Role role, Output output, String requestId, Completion completion) {
        enqueue(new Change(role, output, requestId, completion));
    }

    /** Never fails: after completion the camera no longer uses the output's surface. */
    public void detach(Role role, String requestId, Runnable done) {
        enqueue(new Change(role, null, requestId, error -> done.run()));
    }

    /** Closes the camera and ends the thread. Nothing may be attached or detached afterwards. */
    public void release() {
        handler.post(this::closeDevice);
        thread.quitSafely();
    }

    private void enqueue(Change change) {
        handler.post(() -> {
            changes.add(change);
            nextChange();
        });
    }

    /** Takes the next change if none is running, and works towards the outputs it asks for. */
    private void nextChange() {
        if (changing || changes.isEmpty()) return;
        changing = true;
        Change change = changes.remove();
        requestId = change.requestId;
        Map<Role, Output> before = active;
        Map<Role, Output> after = new EnumMap<>(before);
        if (change.output != null) after.put(change.role, change.output);
        else after.remove(change.role);

        if (change.output == null && !before.containsKey(change.role)) {
            finishChange(change, null);
            return;
        }
        CameraPlan plan;
        try {
            plan = plan(after);
        } catch (MediaException e) {
            if (change.output == null) endAll(after, e.toProto());
            finishChange(change, e.toProto());
            return;
        }
        apply(plan, after, error -> {
            if (error == null) {
                active = after;
                finishChange(change, null);
            } else if (change.output == null) {
                endAll(after, error);
                finishChange(change, null);
            } else {
                report(change, error);
                rollBack(before);
            }
        });
    }

    /** Restores the outputs from before a failed attach. If that fails too, their owners get a fault. */
    private void rollBack(Map<Role, Output> before) {
        CameraPlan plan;
        try {
            plan = plan(before);
        } catch (MediaException e) {
            endAll(before, e.toProto());
            continueWithNext();
            return;
        }
        MediaLog.i(COMPONENT, requestId, "restoring the previous camera outputs");
        apply(plan, before, second -> {
            if (second != null) endAll(before, second);
            continueWithNext();
        });
    }

    private void finishChange(Change change, Error error) {
        report(change, error);
        continueWithNext();
    }

    private void report(Change change, Error error) {
        callbackHandler.post(() -> change.completion.done(error));
    }

    /** Every change must end here once, or all later ones wait forever. */
    private void continueWithNext() {
        changing = false;
        nextChange();
    }

    /** Closes the camera and tells the owner of each output that its video has ended. */
    private void endAll(Map<Role, Output> outputs, Error error) {
        closeDevice();
        active = new EnumMap<>(Role.class);
        for (Role role : outputs.keySet()) callbackHandler.post(() -> faults.onCameraFault(role, error));
    }

    /** Null when nothing wants the camera. */
    private CameraPlan plan(Map<Role, Output> outputs) throws MediaException {
        return outputs.isEmpty() ? null : CameraPlan.resolve(
                video(outputs, Role.STREAM), video(outputs, Role.RECORDING), catalog);
    }

    private static VideoConfig video(Map<Role, Output> outputs, Role role) {
        Output output = outputs.get(role);
        return output == null ? null : output.video;
    }

    /**
     * Makes the camera run as planned. An open device is used again where possible, because opening is slow.
     *
     * @param plan {@code null} when nothing wants the camera
     */
    private void apply(CameraPlan plan, Map<Role, Output> outputs, Completion completion) {
        closeSession();
        if (plan == null) {
            closeDevice();
            completion.done(null);
            return;
        }
        Output stream = outputs.get(Role.STREAM);
        if (stream != null && stream.direct && plan.shared) {
            // Only closing the device makes the camera let go of the encoder surface for GL to use.
            if (stream.cameraHoldsEncoder) closeDevice();
            stream.direct = false;
        }
        if (device != null && !device.getId().equals(plan.cameraId)) closeDevice();

        attempt = new Attempt(plan, outputs, completion);
        handler.postDelayed(attempt.timeout, CONFIGURE_TIMEOUT_MS);
        if (device != null) configure(attempt);
        else open(attempt);
    }

    @SuppressLint("MissingPermission") // checked before a stream or recording starts
    private void open(Attempt opening) {
        try {
            manager.openCamera(opening.plan.cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(@NonNull CameraDevice camera) {
                    if (!opening.isCurrent()) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    configure(opening);
                }

                @Override
                public void onDisconnected(@NonNull CameraDevice camera) {
                    lost(camera, opening, "Another app or the system took the camera.");
                }

                @Override
                public void onError(@NonNull CameraDevice camera, int error) {
                    lost(camera, opening, openError(error));
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            opening.fail("The camera could not be opened.", e);
        }
    }

    /** The device is gone or failed, while it was being opened, being set up, or running. */
    private void lost(CameraDevice camera, Attempt opening, String message) {
        boolean wasActive = camera == device;
        camera.close();
        if (!wasActive) {
            opening.fail(message, null);
            return;
        }
        if (attempt != null) {
            attempt.fail(message, null);
        } else {
            MediaLog.e(COMPONENT, requestId, message, null);
            endAll(active, MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, message));
        }
    }

    /** Asks each output for its surface and makes a capture session with them. */
    private void configure(Attempt configuring) {
        CameraPlan plan = configuring.plan;
        List<Surface> surfaces = new ArrayList<>();
        try {
            for (Output output : configuring.outputs.values()) {
                output.cameraHoldsEncoder = output.direct;
                surfaces.add(output.surface(plan, output.direct));
            }
            CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession configured) {
                    if (!configuring.isCurrent()) return;
                    session = configured;
                    startCapture(configuring, surfaces);
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession failed) {
                    configuring.fail(plan.shared
                            ? "The camera cannot stream and record in these sizes at the same time. Try a smaller size."
                            : "The camera refused this size and frame rate.", null);
                }
            };
            if (plan.highSpeed) device.createConstrainedHighSpeedCaptureSession(surfaces, callback, handler);
            else device.createCaptureSession(surfaces, callback, handler);
        } catch (MediaException e) {
            configuring.fail(e.getMessage(), e);
        } catch (CameraAccessException | RuntimeException e) {
            configuring.fail("The camera could not be set up for this size and frame rate.", e);
        }
    }

    /** Starts the endless capture into all surfaces. The attempt succeeds here. */
    private void startCapture(Attempt starting, List<Surface> surfaces) {
        CameraPlan plan = starting.plan;
        try {
            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            for (Surface surface : surfaces) request.addTarget(surface);
            request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    plan.highSpeed ? new Range<>(plan.fps, plan.fps) : catalog.fpsRange(plan.cameraId, plan.fps));
            if (catalog.hasContinuousFocus(plan.cameraId)) {
                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            }
            if (plan.highSpeed) {
                CameraConstrainedHighSpeedCaptureSession fast = (CameraConstrainedHighSpeedCaptureSession) session;
                fast.setRepeatingBurst(fast.createHighSpeedRequestList(request.build()), null, handler);
            } else {
                session.setRepeatingRequest(request.build(), null, handler);
            }
        } catch (CameraAccessException | RuntimeException e) {
            starting.fail("The camera could not start at this size and frame rate.", e);
            return;
        }
        MediaLog.i(COMPONENT, requestId, "camera " + plan.cameraId + " running at " + plan.fps + " fps"
                + (plan.highSpeed ? ", high speed" : "") + ", outputs " + starting.outputs.keySet());
        starting.succeed();
    }

    private void closeSession() {
        if (session == null) return;
        try {
            session.close();
        } catch (RuntimeException e) {
            MediaLog.w(COMPONENT, requestId, "Closing the camera session failed", e);
        }
        session = null;
    }

    private void closeDevice() {
        closeSession();
        if (device == null) return;
        device.close();
        device = null;
    }

    /** Turns Android's error code into a text for the operator. */
    private static String openError(int error) {
        switch (error) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE:
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE:
                return "Another app is using the camera.";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED:
                return "Android blocks the camera. Open the app on the phone once; if that does not help, "
                        + "check the camera setting of the phone.";
            default:
                return "The phone's camera failed. Restart the phone if this repeats.";
        }
    }
}
