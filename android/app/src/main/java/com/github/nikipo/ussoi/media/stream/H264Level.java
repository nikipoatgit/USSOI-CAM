package com.github.nikipo.ussoi.media.stream;

import android.media.MediaCodecInfo.CodecProfileLevel;

/** The lowest H.264 level that allows a size, rate and bitrate (table A-1 of the standard). */
final class H264Level {
    // level constant, macroblocks per second, macroblocks per frame, kbit/s for Baseline and Main
    private static final int[][] LEVELS = {
            {CodecProfileLevel.AVCLevel31, 108_000, 3_600, 14_000},
            {CodecProfileLevel.AVCLevel32, 216_000, 5_120, 20_000},
            {CodecProfileLevel.AVCLevel4, 245_760, 8_192, 20_000},
            {CodecProfileLevel.AVCLevel41, 245_760, 8_192, 50_000},
            {CodecProfileLevel.AVCLevel42, 522_240, 8_704, 50_000},
            {CodecProfileLevel.AVCLevel5, 589_824, 22_080, 135_000},
            {CodecProfileLevel.AVCLevel51, 983_040, 36_864, 240_000},
            {CodecProfileLevel.AVCLevel52, 2_073_600, 36_864, 240_000},
    };

    private H264Level() {
    }

    /**
     * Finds the lowest level that allows this video. The smallest level in the table is 3.1.
     * @param bitrateBps bit/s
     * @return an {@code AVCLevel} constant of {@link CodecProfileLevel}, or 0 when no level fits
     */
    static int lowestFor(int width, int height, int fps, int bitrateBps) {
        long perFrame = (long) ((width + 15) / 16) * ((height + 15) / 16);
        for (int[] level : LEVELS) {
            if (perFrame * fps <= level[1] && perFrame <= level[2] && bitrateBps <= level[3] * 1000L) return level[0];
        }
        return 0;
    }
}
