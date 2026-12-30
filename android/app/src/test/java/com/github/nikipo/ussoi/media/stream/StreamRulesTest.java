package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.FakeCameras;

import org.junit.Test;
import org.junit.function.ThrowingRunnable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ussoi.v1.CameraView;
import ussoi.v1.StartStream;
import ussoi.v1.StreamMode;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.ViewLayout;

public class StreamRulesTest {
    private static final StreamMode WEBRTC = StreamMode.STREAM_MODE_WEBRTC;
    private static final StreamMode H264 = StreamMode.STREAM_MODE_H264_UDP;

    private final FakeCameras cameras = new FakeCameras();
    private final Map<String, VideoConfig> recordings = new LinkedHashMap<>();
    private final StreamRules rules = new StreamRules(cameras, () -> recordings);

    private static VideoConfig video(String camera, int width, int height, int fps) {
        return VideoConfig.newBuilder().setCameraId(camera).setWidth(width).setHeight(height).setFps(fps)
                .setBitrateBps(2_000_000).build();
    }

    private static StartStream direct(StreamMode mode, String camera, int fps) {
        return StartStream.newBuilder().setMode(mode).setVideo(video(camera, 1280, 720, fps)).build();
    }

    private static CameraView view(String... ids) {
        return CameraView.newBuilder().addAllCameraIds(List.of(ids)).setLayout(ViewLayout.VIEW_LAYOUT_ONE_LARGE).build();
    }

    private static StartStream joined(StreamMode mode, String... ids) {
        return direct(mode, "back", 30).toBuilder().setView(view(ids)).build();
    }

    private static UpdateStream show(String... ids) {
        return UpdateStream.newBuilder().setView(view(ids)).build();
    }

    private static void refused(String expected, ThrowingRunnable work) {
        MediaException e = assertThrows(MediaException.class, work);
        assertEquals(expected, e.toProto().getCode().name().replace("ERROR_CODE_", "") + ": " + e.getMessage());
    }

    @Test
    public void aStartWithoutViewStaysAsItWas() throws MediaException {
        for (boolean several : new boolean[]{true, false}) {
            if (!several) cameras.limits = null;
            StartStream command = direct(WEBRTC, "back", 30);
            assertEquals(command, rules.check(command));
            assertFalse(StreamRules.isJoined(command));
            assertEquals(direct(H264, "back", 120), rules.check(direct(H264, "back", 120)));
            refused("UNSUPPORTED: This camera cannot do 1280x720 at 60 fps.", () -> rules.check(direct(H264, "back", 60)));
            refused("UNSUPPORTED: WebRTC mode sends at most 60 fps. Use H.264 over UDP for higher rates.",
                    () -> rules.check(direct(WEBRTC, "back", 120)));
            refused("INVALID_ARGUMENT: Choose a stream mode.", () -> rules.check(StartStream.getDefaultInstance()));
        }
    }

    @Test
    public void aDirectStreamFitsToTheRecordingAsBefore() throws MediaException {
        recordings.put("back", video("back", 1280, 720, 15));
        refused("INVALID_ARGUMENT: The recording rate (15 fps) must be at least the stream rate (30 fps).",
                () -> rules.check(direct(WEBRTC, "back", 30)));
        refused("INVALID_ARGUMENT: Stream and recording must use the same camera. Pick the camera that is already in use.",
                () -> rules.check(direct(WEBRTC, "front", 30)));
        rules.check(direct(WEBRTC, "usb1", 30));
    }

    @Test
    public void aViewSetsTheCameraAndMayMissOne() throws MediaException {
        cameras.unplugged.add("usb1");
        StartStream checked = rules.check(joined(H264, "usb1", "front"));
        assertTrue(StreamRules.isJoined(checked));
        assertEquals("usb1", checked.getVideo().getCameraId());
        StartStream noLayout = joined(WEBRTC, "back").toBuilder().setView(CameraView.newBuilder().addCameraIds("back")).build();
        assertEquals(ViewLayout.VIEW_LAYOUT_EQUAL, rules.check(noLayout).getView().getLayout());
    }

    @Test
    public void refusesViewsThePhoneCannotShow() {
        refused("INVALID_ARGUMENT: Choose at least one camera.", () -> rules.check(joined(WEBRTC)));
        refused("INVALID_ARGUMENT: A camera can be shown only once.", () -> rules.check(joined(WEBRTC, "back", "back")));
        refused("INVALID_ARGUMENT: This phone does not have that camera.", () -> rules.check(joined(WEBRTC, "x")));
        refused("UNSUPPORTED: This phone cannot run BACK and FRONT at the same time.",
                () -> rules.check(joined(WEBRTC, "back", "front")));
        cameras.limits = cameras.limits.toBuilder().setMaxViewCameras(2).build();
        refused("INVALID_ARGUMENT: This phone shows at most 2 cameras at once.",
                () -> rules.check(joined(WEBRTC, "back", "usb1", "usb2")));
        cameras.limits = cameras.limits.toBuilder().setMaxViewCameras(1).build();
        refused("INVALID_ARGUMENT: This phone shows only one camera at a time.",
                () -> rules.check(joined(WEBRTC, "back", "usb1")));
        recordings.put("back", video("back", 1280, 720, 30));
        refused("INVALID_STATE: BACK is recording, and this phone cannot run FRONT at the same time. Stop that recording first.",
                () -> rules.check(joined(WEBRTC, "front")));
    }

    @Test
    public void refusesPicturesThePhoneCannotSend() throws MediaException {
        StartStream odd = joined(H264, "back").toBuilder().setVideo(video("back", 1281, 720, 30)).build();
        refused("UNSUPPORTED: This phone cannot send 1281x720 at 30 fps.", () -> rules.check(odd));
        StartStream fast = joined(H264, "back", "usb1").toBuilder().setVideo(video("back", 1280, 720, 120)).build();
        refused("UNSUPPORTED: 120 fps works only with one camera that offers it.", () -> rules.check(fast));
        assertFalse(StreamRules.isJoined(rules.check(fast.toBuilder().setView(view("back")).build())));
    }

    @Test
    public void aViewChangesInBothModesAndGoesBeforeTheCamera() throws MediaException {
        for (StreamMode mode : new StreamMode[]{WEBRTC, H264}) {
            UpdateStream both = show("usb1", "back").toBuilder().setCameraId("front").setPaused(true).build();
            assertEquals(both.toBuilder().clearCameraId().build(), rules.check(both, joined(mode, "back")));
            refused("INVALID_ARGUMENT: Choose at least one camera.", () -> rules.check(show(), joined(mode, "back")));
        }
    }

    @Test
    public void aCameraChangeOfAJoinedStreamBecomesAView() throws MediaException {
        UpdateStream front = UpdateStream.newBuilder().setCameraId("front").build();
        assertEquals(show("front"), rules.check(front, joined(WEBRTC, "back", "usb1")));
        refused("UNSUPPORTED: In H.264 mode, stop the stream to change the camera. Rotation is not available.",
                () -> rules.check(front, joined(H264, "back")));
    }

    @Test
    public void aDirectStreamKeepsToOneCamera() throws MediaException {
        UpdateStream front = UpdateStream.newBuilder().setCameraId("front").build();
        assertEquals(front, rules.check(front, direct(WEBRTC, "back", 30)));
        assertEquals(front, rules.check(show("front"), direct(WEBRTC, "back", 30)));
        assertEquals(UpdateStream.getDefaultInstance(), rules.check(show("back"), direct(H264, "back", 120)));
        refused("INVALID_STATE: This stream shows one camera only. Stop it and start it again to show several.",
                () -> rules.check(show("back", "usb1"), direct(WEBRTC, "back", 30)));
        refused("INVALID_ARGUMENT: Rotation must be 0, 90, 180 or 270.",
                () -> rules.check(UpdateStream.newBuilder().setRotationDegrees(45).build(), direct(WEBRTC, "back", 30)));
    }
}
