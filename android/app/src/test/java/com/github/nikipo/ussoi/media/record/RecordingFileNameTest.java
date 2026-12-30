package com.github.nikipo.ussoi.media.record;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Date;
import java.util.GregorianCalendar;

import ussoi.v1.StreamMode;
import ussoi.v1.VideoConfig;

public class RecordingFileNameTest {

    private static final Date TIME = new GregorianCalendar(2026, 11, 24, 0, 58, 33).getTime();

    private static String name(StreamMode mode, boolean highSpeed, int fps, int part) {
        VideoConfig video = VideoConfig.newBuilder().setWidth(1280).setHeight(720).setFps(fps).build();
        return new RecordingFileName(mode, highSpeed, "").of(TIME, video, part);
    }

    @Test
    public void startsWithTheMode() {
        assertEquals("WebRTC_20261224_005833_1280x720_30fps.mp4", name(StreamMode.STREAM_MODE_WEBRTC, false, 30, 1));
        assertEquals("H264_20261224_005833_1280x720_30fps.mp4", name(StreamMode.STREAM_MODE_H264_UDP, false, 30, 1));
        assertEquals("H264-High_20261224_005833_1280x720_120fps.mp4", name(StreamMode.STREAM_MODE_H264_UDP, true, 120, 1));
    }

    @Test
    public void tellsCamerasApart() {
        VideoConfig video = VideoConfig.newBuilder().setWidth(1280).setHeight(720).setFps(30).build();
        assertEquals("Video_20261224_005833_USB2_1280x720_30fps.mp4",
                new RecordingFileName(StreamMode.STREAM_MODE_UNSPECIFIED, false, "USB 2").of(TIME, video, 1));
    }

    @Test
    public void numbersThePartsAfterTheFirst() {
        assertEquals("H264_20261224_005833_1280x720_30fps_part2.mp4", name(StreamMode.STREAM_MODE_H264_UDP, false, 30, 2));
    }
}
