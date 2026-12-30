package com.github.nikipo.ussoi.media.record;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import ussoi.v1.StreamMode;
import ussoi.v1.VideoConfig;

/**
 * File names such as {@code H264-High_20261224_005833_1280x720_120fps.mp4}: the mode first, then time and video. With
 * several cameras the camera comes after the time, as in {@code WebRTC_20261224_005833_USB2_1280x720_30fps.mp4}.
 */
final class RecordingFileName {
    private final String mode;
    private final String camera;

    /**
     * @param mode      the video mode the operator has chosen
     * @param highSpeed whether the camera runs a high-speed session
     * @param camera    the name of the camera for people, or empty to leave it out
     */
    RecordingFileName(StreamMode mode, boolean highSpeed, String camera) {
        this.mode = word(mode, highSpeed);
        this.camera = camera.replaceAll("[^A-Za-z0-9]", "");
    }

    private static String word(StreamMode mode, boolean highSpeed) {
        switch (mode) {
            case STREAM_MODE_WEBRTC:
                return "WebRTC";
            case STREAM_MODE_H264_UDP:
                return highSpeed ? "H264-High" : "H264";
            default:
                return "Video";
        }
    }

    /**
     * The full file name.
     *
     * @param time when the file begins, written in the phone's time zone
     * @param part counts from 1; long recordings have several
     */
    String of(Date time, VideoConfig video, int part) {
        return mode + "_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(time)
                + (camera.isEmpty() ? "" : "_" + camera) + "_" + video.getWidth() + "x"
                + video.getHeight() + "_" + video.getFps() + "fps" + (part == 1 ? "" : "_part" + part) + ".mp4";
    }
}
