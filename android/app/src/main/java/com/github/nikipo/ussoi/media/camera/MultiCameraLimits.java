package com.github.nikipo.ussoi.media.camera;

import ussoi.v1.MultiCamera;

/** Works out how many cameras the phone may show and record at once. Without Android code, so tests can use it. */
final class MultiCameraLimits {
    /** More tiles are too small to be of use, and too much work for a phone. */
    private static final int MAX_CAMERAS = 4;

    private MultiCameraLimits() {
    }

    /**
     * Gives the limits for {@code DeviceHello}. They grow when another USB camera is plugged in, because a promise for
     * cameras that nobody has seen would let the operator ask for what is always refused.
     *
     * @param builtIn         the phone's own cameras
     * @param builtInTogether how many of them can be open at the same time
     * @param external        external cameras seen so far
     * @param takesExternal   Android supports external cameras on this phone
     * @param encoders        how many H.264 encoders can run at the same time
     * @return {@code null} when the phone has had one camera only and does not support external ones. Without the
     *     combinations
     */
    static MultiCamera of(int builtIn, int builtInTogether, int external, boolean takesExternal, int encoders) {
        if (builtIn + Math.max(external, takesExternal ? 1 : 0) < 2) return null;
        int together = Math.max(1, Math.min(MAX_CAMERAS, builtInTogether + external));
        int encodersForFiles = Math.max(1, encoders - 1); // the stream needs the other one
        return MultiCamera.newBuilder().setMaxViewCameras(together)
                .setMaxRecordings(Math.min(together, encodersForFiles)).build();
    }
}
