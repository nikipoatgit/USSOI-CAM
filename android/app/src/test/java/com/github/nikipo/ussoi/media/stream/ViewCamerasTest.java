package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraPlan;
import com.github.nikipo.ussoi.media.camera.Cameras;
import com.github.nikipo.ussoi.media.camera.FakeCameras;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ussoi.v1.CameraTile;
import ussoi.v1.CameraView;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.StreamState;
import ussoi.v1.VideoConfig;

public class ViewCamerasTest implements ViewCameras.Work {
    private static final Error BROKEN = MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "broken");
    private static final VideoConfig PICTURE = VideoConfig.newBuilder().setWidth(1280).setHeight(720).setFps(30).build();

    private final FakeCameras cameras = new FakeCameras();
    private final Set<String> recording = new HashSet<>();
    private final Set<String> broken = new HashSet<>();
    private final List<String> log = new ArrayList<>();
    private final Map<String, Output> outputs = new HashMap<>();
    /** Cameras answer only when a test runs {@link #waiting}. */
    private boolean slow;
    private final List<Runnable> waiting = new ArrayList<>();
    private long nowMs = 10_000;
    private final ViewCameras view = new ViewCameras(cameras, () -> recording, PICTURE, this, () -> nowMs);

    @Override
    public Output output(VideoConfig video) {
        Output output = new Output(video, false) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) {
                return null;
            }
        };
        outputs.put(video.getCameraId(), output);
        return output;
    }

    @Override
    public void attach(List<Output> outputs, Cameras.Results results) {
        List<String> ids = new ArrayList<>();
        Map<String, Error> failures = new HashMap<>();
        for (Output output : outputs) {
            ids.add(output.cameraId());
            if (broken.contains(output.cameraId())) failures.put(output.cameraId(), BROKEN);
        }
        log.add("attach " + String.join(" ", ids));
        if (slow) waiting.add(() -> results.done(failures));
        else results.done(failures);
    }

    @Override
    public void detach(List<String> cameraIds, Runnable done) {
        log.add("detach " + String.join(" ", cameraIds));
        done.run();
    }

    @Override
    public void draw(List<CameraTile> tiles, PictureLayout.Heat heat) {
        List<String> ids = new ArrayList<>();
        for (CameraTile tile : tiles) ids.add(tile.getCameraId());
        log.add("draw " + String.join(" ", ids));
    }

    @Override
    public void closeTile(String cameraId, String message) {
        log.add("close " + cameraId + " " + message);
    }

    @Override
    public void onChanged() {
        log.add("changed");
    }

    @Override
    public void onCameraFailed(Error error) {
        log.add("failed " + error.getMessage());
    }

    private void show(String... ids) {
        view.show(CameraView.newBuilder().addAllCameraIds(List.of(ids)).build(),
                error -> log.add(error == null ? "ok" : error.getMessage()));
    }

    private void expect(String... entries) {
        assertEquals(List.of(entries), log);
        log.clear();
    }

    @Test
    public void onlyCamerasInTheViewAreOpen() {
        show("back");
        expect("attach back", "draw back", "changed", "ok");
        show("usb1", "back");
        expect("attach usb1", "draw usb1 back", "changed", "ok");
        show("back", "usb1");
        expect("draw back usb1", "changed", "ok");
        show("front");
        expect("detach back usb1", "attach front", "draw front", "close back null", "close usb1 null", "changed", "ok");
        assertNull(view.videoOf("back"));
        assertEquals(1280, view.videoOf("front").getWidth());
    }

    @Test
    public void changesRunInTurn() {
        slow = true;
        show("back");
        show("usb1");
        show("usb2");
        expect("attach back");
        waiting.remove(0).run();
        expect("draw back", "changed", "ok", "detach back", "attach usb1");
        waiting.remove(0).run();
        waiting.remove(0).run();
        expect("draw usb1", "close back null", "changed", "ok", "detach usb1", "attach usb2",
                "draw usb2", "close usb1 null", "changed", "ok");
    }

    @Test
    public void aMissingCameraHasAMessageAndComesBack() {
        cameras.unplugged.add("usb1");
        show("back", "usb1");
        expect("attach back", "draw back usb1", "close usb1 Not connected", "changed", "ok");
        cameras.unplugged.clear();
        view.refresh();
        expect("attach usb1", "draw back usb1");
        cameras.unplugged.add("usb1");
        view.onFault(outputs.get("usb1"), BROKEN);
        expect("close usb1 Not connected");
    }

    @Test
    public void oneFailureDoesNotStopTheOthers() {
        broken.add("usb1");
        show("back", "usb1");
        expect("attach back usb1", "draw back usb1", "close usb1 Camera failed", "failed USB1: broken", "changed", "ok");
        Output old = outputs.get("back");
        view.onFault(old, BROKEN);
        expect("close back Camera failed", "failed BACK: broken");
        view.onFault(old, BROKEN);
        expect();
    }

    @Test
    public void whenNothingRunsTheOldViewComesBack() {
        show("back");
        log.clear();
        broken.add("usb1");
        show("usb1");
        expect("detach back", "attach usb1", "draw usb1", "close back null", "close usb1 Camera failed", "broken",
                "attach back", "draw back");
        assertEquals("back", view.view().getCameraIds(0));
    }

    @Test
    public void aRecordingGoesBeforeTheView() {
        show("front");
        log.clear();
        recording.add("back");
        view.onFault(outputs.get("front"), BROKEN);
        expect("close front Not available while recording", "failed broken");
        view.refresh();
        expect("draw front", "close front Not available while recording");
        recording.clear();
        view.refresh();
        expect("attach front", "draw front");
    }

    @Test
    public void aCameraThatIsFreeAgainComesBackButABrokenOneIsNotTriedForever() {
        show("front");
        view.onFault(outputs.get("front"), BROKEN);
        log.clear();
        broken.add("front");
        view.onCameraFree("front");
        expect("attach front", "draw front", "close front Camera failed");
        view.onCameraFree("front"); // from the failed try
        expect();
        broken.clear();
        nowMs += ViewCameras.OWN_REPORT_MS;
        view.onCameraFree("usb1");
        view.onCameraFree("front");
        expect("attach front", "draw front");
        view.onCameraFree("front");
        expect();
    }

    @Test
    public void aRecordingThatBeginsTriesNoCameraAgain() {
        broken.add("front");
        show("usb1", "front");
        log.clear();
        recording.add("back");
        view.renewMessages();
        expect("close front Not available while recording");
    }

    @Test
    public void theStateHasTheViewAndItsTiles() {
        CameraView both = CameraView.newBuilder().addCameraIds("back").addCameraIds("usb1")
                .setLayout(ussoi.v1.ViewLayout.VIEW_LAYOUT_ONE_LARGE).build();
        StreamState.Builder state = StreamState.newBuilder().setVideo(PICTURE);
        StreamState normal = StreamService.withView(state, both, PictureLayout.Heat.NORMAL);
        assertEquals(both, normal.getView());
        assertEquals("usb1", normal.getTiles(1).getCameraId());
        assertEquals(false, normal.getReducedByPhone());
        assertEquals(true, StreamService.withView(state, both, PictureLayout.Heat.VERY_HOT).getReducedByPhone());
    }

    @Test
    public void aRecordingCameraStaysConnectedWhenItLeavesTheView() {
        show("back");
        recording.add("back");
        log.clear();
        show("usb1");
        expect("attach usb1", "draw usb1", "changed", "ok");
        broken.add("usb2");
        show("usb2");
        expect("detach usb1", "attach usb2", "draw usb2", "close usb1 null", "close usb2 Camera failed", "broken",
                "attach usb1", "draw usb1");
        show("back");
        expect("detach usb1", "draw back", "close usb1 null", "changed", "ok");
        show("usb1");
        recording.clear();
        log.clear();
        view.refresh();
        expect("detach back", "draw usb1", "close back null");
    }

    @Test
    public void anEndedStreamAnswersAllAndOpensNothing() {
        slow = true;
        show("back");
        show("usb1");
        view.close();
        waiting.remove(0).run();
        expect("attach back", "The stream was stopped.", "The stream was stopped.");
        view.refresh();
        expect();
    }

    @Test
    public void aCameraRunsInTheSizeOfThePicture() {
        assertEquals("1280x720 30", size("back", 1280, 720, 30));
        assertEquals("1920x1080 30", size("back", 1600, 900, 60));
        assertEquals("nothing covers it", "1280x720 30", size("usb1", 1920, 1080, 60));
        assertEquals("1280x720 15", size("usb1", 640, 480, 15));
    }

    private String size(String camera, int width, int height, int fps) {
        VideoConfig video = ViewCameras.cameraVideo(cameras.find(camera),
                VideoConfig.newBuilder().setWidth(width).setHeight(height).setFps(fps).build());
        return video.getWidth() + "x" + video.getHeight() + " " + video.getFps();
    }

    @Test
    public void heatFollowsAndroid() {
        assertEquals(PictureLayout.Heat.NORMAL, PhoneHeat.heat(1));
        assertEquals(PictureLayout.Heat.HOT, PhoneHeat.heat(2));
        assertEquals(PictureLayout.Heat.VERY_HOT, PhoneHeat.heat(3));
        assertEquals(PictureLayout.Heat.VERY_HOT, PhoneHeat.heat(6));
    }
}
