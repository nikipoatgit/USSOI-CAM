package com.github.nikipo.ussoi.media.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.MediaException;

import org.junit.Test;

import java.util.List;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

public class CameraPlanTest {
    /** 720p and 1080p to 30 fps (720p also 60), and 1080p at 240 in high speed. */
    private final CameraPlan.Capabilities caps = (id, w, h, fps, highSpeed) ->
            highSpeed ? h == 1080 && fps == 240 : fps <= 30 || (h == 720 && fps == 60);

    private static VideoConfig video(String camera, int height, int fps) {
        return VideoConfig.newBuilder().setCameraId(camera).setWidth(height * 16 / 9).setHeight(height)
                .setFps(fps).build();
    }

    private ErrorCode error(VideoConfig stream, VideoConfig recording) {
        return assertThrows(MediaException.class, () -> CameraPlan.resolve(stream, recording, caps))
                .toProto().getCode();
    }

    @Test
    public void aSingleOutputUsesHighSpeedOnlyWhenNeeded() throws MediaException {
        CameraPlan normal = CameraPlan.resolve(video("0", 1080, 30), null, caps);
        assertFalse(normal.highSpeed || normal.shared);
        CameraPlan fast = CameraPlan.resolve(null, video("0", 1080, 240), caps);
        assertTrue(fast.highSpeed);
        assertEquals(240, fast.fps);
    }

    @Test
    public void theRecordingSetsTheCameraRate() throws MediaException {
        CameraPlan plan = CameraPlan.resolve(video("0", 720, 30), video("0", 720, 60), caps);
        assertTrue(plan.shared);
        assertEquals(60, plan.fps);
        assertEquals(720, plan.streamHeight);
    }

    @Test
    public void highSpeedGivesBothOutputsOneSize() throws MediaException {
        CameraPlan plan = CameraPlan.resolve(video("0", 720, 30), video("0", 1080, 240), caps);
        assertTrue(plan.highSpeed);
        assertEquals(1080, plan.streamHeight);
    }

    @Test
    public void highSpeedLeavesTheStreamThirtyFramesPerSecond() {
        assertEquals(ErrorCode.ERROR_CODE_UNSUPPORTED, error(video("0", 1080, 240), video("0", 1080, 240)));
        assertEquals(ErrorCode.ERROR_CODE_UNSUPPORTED, error(video("0", 720, 60), video("0", 1080, 240)));
    }

    @Test
    public void conflictsAreRefused() {
        assertEquals(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, error(video("0", 720, 30), video("1", 720, 30)));
        assertEquals(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, error(video("0", 720, 60), video("0", 1080, 30)));
        assertEquals(ErrorCode.ERROR_CODE_UNSUPPORTED, error(video("0", 720, 240), null));
    }

    @Test
    public void aStreamThatTakesAnyRateNeverStopsARecording() throws MediaException {
        VideoConfig stream = video("0", 720, 60);
        assertEquals(stream, CameraPlan.streamBeside(stream, null, caps));
        for (VideoConfig recording : List.of(video("0", 1080, 15), video("0", 720, 60), video("0", 1080, 240))) {
            CameraPlan plan = CameraPlan.resolve(CameraPlan.streamBeside(stream, recording, caps), recording, caps);
            assertEquals(recording.getFps(), plan.fps);
        }
    }

    @Test
    public void camerasGetNamesForPeople() {
        assertEquals(List.of("Back", "Front", "Back wide", "Back telephoto", "Back telephoto 2", "USB", "USB 2"),
                CameraLabels.label(List.of(
                        new CameraLabels.Lens("Back", 1.2), new CameraLabels.Lens("Front", 1.3),
                        new CameraLabels.Lens("Back", 1.8), new CameraLabels.Lens("Back", 0.5),
                        new CameraLabels.Lens("Back", 0.3), new CameraLabels.Lens("USB", 0),
                        new CameraLabels.Lens("USB", 0))));
    }

    @Test
    public void defaultBitratesFollowThePixelRate() throws MediaException {
        assertEquals(2_200_000, Bitrates.stream(1280, 720, 30));
        assertEquals(5_000_000, Bitrates.stream(1920, 1080, 30));
        assertEquals(22_400_000, Bitrates.stream(1920, 1080, 240));
        assertEquals(12_400_000, Bitrates.recording(1920, 1080, 30));
        assertEquals(500_000, Bitrates.stream(320, 240, 15));
        Bitrates.requireValid(0);
        assertThrows(MediaException.class, () -> Bitrates.requireValid(-5));
    }
}
