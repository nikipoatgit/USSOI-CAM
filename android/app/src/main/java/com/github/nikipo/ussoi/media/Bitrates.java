package com.github.nikipo.ussoi.media;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * Default bitrates from the pixel rate, and the allowed range. Frames above 30 fps differ less, so they count half.
 * In a {@link VideoConfig} the bitrate 0 means that the phone picks the default.
 */
public final class Bitrates {
    /** Lowest bitrate a request may ask for, in bit/s. */
    private static final int MIN = 100_000;
    /** Highest bitrate a request may ask for, in bit/s. */
    private static final int MAX = 200_000_000;

    private static final double STREAM_BITS_PER_PIXEL = 0.08;
    private static final double RECORDING_BITS_PER_PIXEL = 0.2;
    /** Highest default for a stream, in bit/s. A request may ask for more. */
    private static final int STREAM_CEILING = 25_000_000;
    /** Highest default for a recording, in bit/s. A request may ask for more. */
    private static final int RECORDING_CEILING = 100_000_000;

    private Bitrates() {
    }

    /**
     * Returns the default bitrate of a stream.
     * @return bit/s, from 500 kbit/s to 25 Mbit/s
     */
    public static int stream(int width, int height, int fps) {
        return rate(width, height, fps, STREAM_BITS_PER_PIXEL, STREAM_CEILING);
    }

    /**
     * Returns the default bitrate of a recording. It is higher than for a stream, because no network limits it.
     * @return bit/s, from 500 kbit/s to 100 Mbit/s
     */
    public static int recording(int width, int height, int fps) {
        return rate(width, height, fps, RECORDING_BITS_PER_PIXEL, RECORDING_CEILING);
    }

    /** Fills in the stream default if the bitrate is 0. Any other bitrate stays, also one that is not valid. */
    public static VideoConfig withStreamDefault(VideoConfig v) {
        return v.getBitrateBps() != 0 ? v
                : v.toBuilder().setBitrateBps(stream(v.getWidth(), v.getHeight(), v.getFps())).build();
    }

    /** Fills in the recording default if the bitrate is 0. Any other bitrate stays, also one that is not valid. */
    public static VideoConfig withRecordingDefault(VideoConfig v) {
        return v.getBitrateBps() != 0 ? v
                : v.toBuilder().setBitrateBps(recording(v.getWidth(), v.getHeight(), v.getFps())).build();
    }

    /**
     * Refuses a bitrate outside the allowed range.
     * 0 asks for the default and is valid. Proto uint32 values above 2^31 arrive as negative ints and are refused too.
     * @throws MediaException with {@code INVALID_ARGUMENT} if the bitrate is out of range
     */
    public static void requireValid(int bitrateBps) throws MediaException {
        if (bitrateBps == 0 || (bitrateBps >= MIN && bitrateBps <= MAX)) return;
        throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "Bitrate must be between "
                + MIN / 1000 + " kbit/s and " + MAX / 1_000_000 + " Mbit/s.");
    }

    /** Rounds to 100 kbit/s and keeps the result between 500 kbit/s and the ceiling. */
    private static int rate(int width, int height, int fps, double bitsPerPixel, int ceiling) {
        double effectiveFps = fps <= 30 ? fps : 30 + (fps - 30) / 2.0;
        double bps = (double) width * height * effectiveFps * bitsPerPixel;
        long rounded = Math.round(bps / 100_000) * 100_000;
        return (int) Math.max(500_000, Math.min(ceiling, rounded));
    }
}
