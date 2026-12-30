package com.github.nikipo.ussoi.media.camera;

import java.util.List;

import ussoi.v1.Camera;
import ussoi.v1.MultiCamera;

/** All that requests are checked against. {@link CameraCatalog} answers it in the app, and a fake in tests. */
public interface CameraInfo extends CameraRules, CameraPlan.Capabilities {
    /** All cameras that were connected since the app started, for {@code DeviceState.camera_list}. */
    List<Camera> allCameras();

    /**
     * What this phone can do with several cameras, for {@code DeviceHello}. It changes when a new camera is plugged in.
     *
     * @return {@code null} when it uses one camera only
     */
    MultiCamera multiCamera();

    /** Whether the phone has an encoder for a picture of this size and rate. */
    boolean canEncode(int width, int height, int fps);

    /** One camera of {@link #allCameras}, or {@code null} if the phone never had it. */
    default Camera find(String cameraId) {
        for (Camera camera : allCameras()) if (camera.getCameraId().equals(cameraId)) return camera;
        return null;
    }
}
