package com.github.nikipo.ussoi.media.camera;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;

import java.util.ArrayList;
import java.util.List;

/** The phone's H.264 encoders, hardware first. */
public final class AvcCodecs {
    private static List<MediaCodecInfo> encoders;

    private AvcCodecs() {
    }

    /** Returns null when no encoder on this phone supports the size at this rate. */
    public static MediaCodecInfo find(int width, int height, int fps) {
        for (MediaCodecInfo info : encoders()) {
            MediaCodecInfo.VideoCapabilities video = info
                    .getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).getVideoCapabilities();
            if (video != null && video.areSizeAndRateSupported(width, height, fps)) return info;
        }
        return null;
    }

    private static synchronized List<MediaCodecInfo> encoders() {
        if (encoders != null) return encoders;
        List<MediaCodecInfo> hardware = new ArrayList<>();
        List<MediaCodecInfo> software = new ArrayList<>();
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if (type.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_AVC)) {
                    (isSoftware(info.getName()) ? software : hardware).add(info);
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
