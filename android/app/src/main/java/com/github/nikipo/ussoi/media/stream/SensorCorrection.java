package com.github.nikipo.ussoi.media.stream;

import android.graphics.Matrix;

import com.github.nikipo.ussoi.media.camera.CameraCatalog;

/** Undoes what Android does to camera frames that are read as a texture. */
final class SensorCorrection {
    private SensorCorrection() {
    }

    /**
     * Android turns texture frames to portrait and mirrors the front camera. The result undoes both.
     * @param cameraId a camera of the catalog
     * @return a matrix for texture coordinates, to put before the frame's own
     */
    static Matrix of(CameraCatalog catalog, String cameraId) {
        Matrix correction = new Matrix();
        correction.preTranslate(0.5f, 0.5f);
        if (catalog.isFront(cameraId)) correction.preScale(-1f, 1f);
        correction.preRotate(-catalog.sensorOrientation(cameraId));
        correction.preTranslate(-0.5f, -0.5f);
        return correction;
    }
}
