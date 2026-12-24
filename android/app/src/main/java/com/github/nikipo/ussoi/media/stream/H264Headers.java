package com.github.nikipo.ussoi.media.stream;

/** Makes every keyframe decodable on its own, so that a browser can start or recover at any of them. */
final class H264Headers {
    private static final int NAL_SLICE_IDR = 5;
    private static final int NAL_SPS = 7;

    private H264Headers() {
    }

    /**
     * Puts SPS and PPS in front unless the encoder already did.
     * @param parameterSets SPS and PPS in Annex-B form
     * @param keyframe one Annex-B access unit
     * @return {@code keyframe} itself if it has an SPS, otherwise a new array
     */
    static byte[] withParameterSets(byte[] parameterSets, byte[] keyframe) {
        if (hasSpsBeforeSlice(keyframe)) return keyframe;
        byte[] result = new byte[parameterSets.length + keyframe.length];
        System.arraycopy(parameterSets, 0, result, 0, parameterSets.length);
        System.arraycopy(keyframe, 0, result, parameterSets.length, keyframe.length);
        return result;
    }

    /** Looks at the NAL units up to the first slice, which holds the picture. The rest need not be searched. */
    private static boolean hasSpsBeforeSlice(byte[] frame) {
        for (int i = 0; i + 3 < frame.length; i++) {
            if (frame[i] != 0 || frame[i + 1] != 0 || frame[i + 2] != 1) continue;
            int type = frame[i + 3] & 0x1F;
            if (type == NAL_SPS) return true;
            if (type >= 1 && type <= NAL_SLICE_IDR) return false;
        }
        return false;
    }
}
