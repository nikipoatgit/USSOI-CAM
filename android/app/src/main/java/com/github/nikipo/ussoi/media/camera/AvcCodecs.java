package com.github.nikipo.ussoi.media.camera;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.util.ArrayList;
import java.util.List;

/** The phone's H.264 encoders, hardware first. */
public final class AvcCodecs {
    private static final class Encoder {
        final MediaCodecInfo info;
        private MediaCodecInfo.VideoCapabilities video;

        Encoder(MediaCodecInfo info) {
            this.info = info;
        }

        /** Kept, because Android parses them again on every call and the catalog asks for each size and rate. */
        MediaCodecInfo.VideoCapabilities video() {
            if (video == null) {
                video = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
            }
            return video;
        }
    }

    private static List<Encoder> encoders;

    private AvcCodecs() {
    }

    /** Returns null when no encoder on this phone supports the size at this rate. */
    public static synchronized MediaCodecInfo find(int width, int height, int fps) {
        for (Encoder encoder : encoders()) {
            MediaCodecInfo.VideoCapabilities video = encoder.video();
            if (video != null && video.areSizeAndRateSupported(width, height, fps)) return encoder.info;
        }
        return null;
    }

    private static List<Encoder> encoders() {
        if (encoders != null) return encoders;
        List<Encoder> hardware = new ArrayList<>();
        List<Encoder> software = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_AVC)) {
                    (isSoftware(info.getName()) ? software : hardware).add(new Encoder(info));
                }
            }
        }
        hardware.addAll(software);
        encoders = hardware;
        return encoders;
    }

    private static boolean isSoftware(String name) {
        return name.startsWith("OMX.google.") || name.startsWith("c2.android.");
    }
}
