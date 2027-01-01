package org.webrtc;

import android.media.MediaCodecInfo;
import android.os.Build;

/**
 * Encodes H.264 in hardware on phones before Android 10 whose encoder the library does not know.
 * There the library trusts only Qualcomm and Samsung and would encode on the CPU, which is too slow for most phones.
 * It is in the package of the library because the library's encoder can only be made from here.
 */
public final class PlainH264EncoderFactory {
    /** As in the library: key frames come only when the receiver asks for one. */
    private static final int KEY_FRAME_INTERVAL_S = 3600;

    /** The H.264 that every browser can show. */
    public static final VideoCodecInfo BASELINE = H264Utils.DEFAULT_H264_BASELINE_PROFILE_CODEC;

    private PlainH264EncoderFactory() {
    }

    /** Whether the library itself would not use this encoder. */
    public static boolean isUnknown(MediaCodecInfo encoder) {
        String name = encoder.getName();
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && !MediaCodecUtils.isSoftwareOnly(encoder)
                && !name.startsWith(MediaCodecUtils.QCOM_PREFIX) && !name.startsWith(MediaCodecUtils.EXYNOS_PREFIX);
    }

    /**
     * Makes the encoder for one stream.
     *
     * @param encoder a hardware encoder for H.264
     * @param codec   what was agreed with the receiver
     * @param egl     the context of the frames' textures
     * @return {@code null} if the encoder takes no frames in a form that the library can give
     */
    public static VideoEncoder create(MediaCodecInfo encoder, VideoCodecInfo codec, EglBase.Context egl) {
        VideoCodecMimeType h264 = VideoCodecMimeType.H264;
        MediaCodecInfo.CodecCapabilities can = encoder.getCapabilitiesForType(h264.mimeType());
        Integer surface = MediaCodecUtils.selectColorFormat(MediaCodecUtils.TEXTURE_COLOR_FORMATS, can);
        Integer yuv = MediaCodecUtils.selectColorFormat(MediaCodecUtils.ENCODER_COLOR_FORMATS, can);
        if (surface == null || yuv == null || !(egl instanceof EglBase14.Context)) return null;
        return new HardwareVideoEncoder(new MediaCodecWrapperFactoryImpl(), encoder.getName(), h264, surface, yuv,
                codec.params, KEY_FRAME_INTERVAL_S, 0, new FramerateBitrateAdjuster(), (EglBase14.Context) egl);
    }
}
