package com.github.nikipo.ussoi.media;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/** Default bitrates from the pixel rate. Frames above 30 fps differ less, so they count half. */
public final class Bitrates {
    private static final int MIN = 100_000;
    private static final int MAX = 200_000_000;

    private static final double STREAM_BITS_PER_PIXEL = 0.08;
    private static final double RECORDING_BITS_PER_PIXEL = 0.2;
    private static final int STREAM_CEILING = 25_000_000;
    private static final int RECORDING_CEILING = 100_000_000;

    private Bitrates() {
    }

    public static int stream(int width, int height, int fps) {
        return rate(width, height, fps, STREAM_BITS_PER_PIXEL, STREAM_CEILING);
    }

    public static int recording(int width, int height, int fps) {
        return rate(width, height, fps, RECORDING_BITS_PER_PIXEL, RECORDING_CEILING);
    }

    public static VideoConfig withStreamDefault(VideoConfig v) {
        return v.getBitrateBps() != 0 ? v
                : v.toBuilder().setBitrateBps(stream(v.getWidth(), v.getHeight(), v.getFps())).build();
    }

    public static VideoConfig withRecordingDefault(VideoConfig v) {
        return v.getBitrateBps() != 0 ? v
                : v.toBuilder().setBitrateBps(recording(v.getWidth(), v.getHeight(), v.getFps())).build();
    }

    /** 0 asks for the default. Proto uint32 values above 2^31 arrive as negative ints and are refused too. */
    public static void requireValid(int bitrateBps) throws MediaException {
        if (bitrateBps == 0 || (bitrateBps >= MIN && bitrateBps <= MAX)) return;
        throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "Bitrate must be between "
                + MIN / 1000 + " kbit/s and " + MAX / 1_000_000 + " Mbit/s.");
    }

    private static int rate(int width, int height, int fps, double bitsPerPixel, int ceiling) {
        double effectiveFps = fps <= 30 ? fps : 30 + (fps - 30) / 2.0;
        double bps = (double) width * height * effectiveFps * bitsPerPixel;
        long rounded = Math.round(bps / 100_000) * 100_000;
        return (int) Math.max(500_000, Math.min(ceiling, rounded));
    }
}
