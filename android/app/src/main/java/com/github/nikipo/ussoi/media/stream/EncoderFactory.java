package com.github.nikipo.ussoi.media.stream;

import android.media.MediaCodecInfo;

import com.github.nikipo.ussoi.media.camera.AvcCodecs;

import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.PlainH264EncoderFactory;
import org.webrtc.VideoCodecInfo;
import org.webrtc.VideoEncoder;
import org.webrtc.VideoEncoderFactory;
import org.webrtc.VideoEncoderFallback;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The encoders of the WebRTC library, and H.264 in hardware on old phones for which the library has none.
 * If the hardware fails, the library's software takes over where it has one.
 */
final class EncoderFactory implements VideoEncoderFactory {
    /** Any hardware encoder can do this size; it only serves to find one. */
    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int FPS = 15;

    private final EglBase.Context egl;
    private final VideoEncoderFactory library;
    /** {@code null} when the library finds what the phone has. */
    private final MediaCodecInfo unknown;

    /** @param egl the context that all video textures share */
    EncoderFactory(EglBase.Context egl) {
        this.egl = egl;
        library = new DefaultVideoEncoderFactory(egl, true, true);
        MediaCodecInfo found = AvcCodecs.find(WIDTH, HEIGHT, FPS);
        unknown = found != null && PlainH264EncoderFactory.isUnknown(found) ? found : null;
    }

    @Override
    public VideoEncoder createEncoder(VideoCodecInfo codec) {
        VideoEncoder fallback = library.createEncoder(codec);
        if (unknown == null || !isH264(codec)) return fallback;
        VideoEncoder hardware = PlainH264EncoderFactory.create(unknown, codec, egl);
        if (hardware == null) return fallback;
        return fallback == null ? hardware : new VideoEncoderFallback(fallback, hardware);
    }

    @Override
    public VideoCodecInfo[] getSupportedCodecs() {
        List<VideoCodecInfo> codecs = new ArrayList<>(Arrays.asList(library.getSupportedCodecs()));
        if (unknown != null && codecs.stream().noneMatch(EncoderFactory::isH264)) codecs.add(0, PlainH264EncoderFactory.BASELINE);
        return codecs.toArray(new VideoCodecInfo[0]);
    }

    private static boolean isH264(VideoCodecInfo codec) {
        return codec.name.equalsIgnoreCase(PlainH264EncoderFactory.BASELINE.name);
    }
}
