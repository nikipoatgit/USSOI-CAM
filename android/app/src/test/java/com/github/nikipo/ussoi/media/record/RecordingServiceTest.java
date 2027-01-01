package com.github.nikipo.ussoi.media.record;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.Cameras;
import com.github.nikipo.ussoi.media.camera.FakeCameras;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ussoi.v1.CameraRecording;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.RecordingState;
import ussoi.v1.StartRecording;
import ussoi.v1.VideoConfig;

/** Files and cameras answer at once, except for the steps that a test holds back in {@link #waiting}. */
public class RecordingServiceTest implements RecordingService.Devices, RecordingService.Listener {
    private static final Error BROKEN = MediaException.error(ErrorCode.ERROR_CODE_ENCODER_ERROR, "broken");

    private final FakeCameras cameras = new FakeCameras();
    private final List<String> log = new ArrayList<>();
    /** The folder of every file, in the order of their start. */
    private final List<String> folders = new ArrayList<>();
    private final Set<String> brokenCameras = new HashSet<>();
    private final Set<String> brokenRecorders = new HashSet<>();
    private final Map<String, Output> outputs = new HashMap<>();
    private boolean slowStart;
    private boolean slowFinish;
    private final List<Runnable> waiting = new ArrayList<>();
    private VideoConfig streamVideo;
    private RecordingState sum = RecordingState.getDefaultInstance();
    private List<CameraRecordingState> states = List.of();
    private final RecordingService service = new RecordingService(cameras, this, recording -> streamVideo, this);

    @Before
    public void quiet() {
        MediaLog.setSink((priority, component, requestId, message, cause) -> { });
    }

    @Override
    public void requirePermission(boolean audio) {
    }

    @Override
    public RecordingFile file(RecordingFileName name, VideoConfig video, boolean audio, RecordingFile.Listener listener) {
        String id = video.getCameraId();
        folders.add(name.folder());
        log.add("file " + id + (name.of(new Date(0), 1).contains(cameras.label(id)) ? " named" : ""));
        return new RecordingFile() {
            @Override
            public void prepare(Prepared result) {
                result.done(null, null);
            }

            @Override
            public void start(Completion result) {
                log.add("write " + id);
                Error error = brokenRecorders.contains(id) ? BROKEN : null;
                if (slowStart) waiting.add(() -> result.done(error));
                else result.done(error);
            }

            @Override
            public void finish(Completion result) {
                log.add("finish " + id);
                if (slowFinish) waiting.add(() -> result.done(null));
                else result.done(null);
            }
        };
    }

    @Override
    public void attach(List<Output> wanted, String requestId, Cameras.Results results) {
        Map<String, Error> failures = new HashMap<>();
        StringBuilder entry = new StringBuilder("attach");
        for (Output output : wanted) {
            entry.append(' ').append(output.cameraId());
            outputs.put(output.cameraId(), output);
            if (brokenCameras.contains(output.cameraId())) failures.put(output.cameraId(), BROKEN);
        }
        log.add(entry.toString());
        results.done(failures);
    }

    @Override
    public void detach(String cameraId, String requestId, Runnable done) {
        done.run();
    }

    @Override
    public void onRecordingState(RecordingState sum, List<CameraRecordingState> cameras) {
        this.sum = sum;
        states = cameras;
    }

    @Override
    public void onRecordingFailed(Error error, String requestId) {
        log.add("failed " + error.getMessage());
    }

    @Override
    public void onRecordingNote(String message, String requestId) {
        log.add(message);
    }

    private static VideoConfig video(String camera, int fps) {
        return VideoConfig.newBuilder().setCameraId(camera).setWidth(1280).setHeight(720).setFps(fps)
                .setBitrateBps(5_000_000).build();
    }

    private static CameraRecording camera(String id, boolean audio) {
        return CameraRecording.newBuilder().setVideo(video(id, 30)).setAudio(audio).build();
    }

    private void start(CameraRecording... each) {
        start(StartRecording.newBuilder().addAllCameras(List.of(each)).build());
    }

    private void start(StartRecording command) {
        service.start("r1", command, error -> log.add("start " + text(error)));
    }

    private void startAll(String... ids) {
        CameraRecording[] each = new CameraRecording[ids.length];
        for (int i = 0; i < ids.length; i++) each[i] = camera(ids[i], false);
        start(each);
    }

    private void stop(String... ids) {
        service.stop("r2", List.of(ids), error -> log.add("stop " + text(error)));
    }

    private static String text(Error error) {
        return error == null ? "ok" : error.getCode().name().replace("ERROR_CODE_", "") + ": " + error.getMessage();
    }

    private void expect(String... entries) {
        assertEquals(List.of(entries), log);
        log.clear();
    }

    /** The phase of every camera, such as {@code back ON, usb1 FAILED}. */
    private String phases() {
        List<String> phases = new ArrayList<>();
        for (CameraRecordingState each : states) {
            phases.add(each.getCameraId() + " " + each.getState().getPhase().name().replace("PHASE_", "")
                    + (each.getWaitingForCamera() ? " waiting" : ""));
        }
        return String.join(", ", phases);
    }

    @Test
    public void aRequestWithoutTheNewFieldsWorksAsBefore() {
        cameras.limits = null;
        StartRecording old = StartRecording.newBuilder().setVideo(video("back", 30)).build();
        start(old);
        expect("file back named", "attach back", "write back", "start ok");
        assertEquals(RecordingState.Phase.PHASE_ON, sum.getPhase());
        assertEquals(video("back", 30), sum.getVideo());
        assertTrue(sum.getStartedAtMs() > 0);
        start(old);
        expect("start INVALID_STATE: BACK is already recording.");
        stop();
        expect("finish back", "stop ok");
        assertEquals(RecordingState.newBuilder().setPhase(RecordingState.Phase.PHASE_OFF).build(), sum);
        stop();
        expect("stop ok");
        start(old.toBuilder().setVideo(video("back", 24)).build());
        expect("start UNSUPPORTED: This camera cannot do 1280x720 at 24 fps.");
        streamVideo = video("front", 30);
        start(old);
        expect("start INVALID_ARGUMENT: Stream and recording must use the same camera. "
                + "Pick the camera that is already in use.");
    }

    @Test
    public void allStartTogetherAndStopOneByOne() {
        slowStart = true;
        startAll("usb1", "back");
        expect("file usb1 named", "file back named", "attach usb1 back", "write usb1", "write back");
        waiting.remove(0).run();
        assertEquals("back STARTING, usb1 STARTING", phases());
        waiting.remove(0).run();
        expect("start ok");
        assertEquals("back ON, usb1 ON", phases());
        assertEquals("back", sum.getVideo().getCameraId());
        stop("usb1");
        expect("finish usb1", "stop ok");
        assertEquals("back ON", phases());
        stop("usb1");
        stop("x");
        expect("stop ok", "stop INVALID_ARGUMENT: This phone does not have that camera.");
        stop();
        expect("finish back", "stop ok");
        assertTrue(service.isIdle());
    }

    @Test
    public void ifOneCannotStartNoneDoes() {
        brokenCameras.add("usb1");
        startAll("back", "usb1");
        expect("file back named", "file usb1 named", "attach back usb1", "start ENCODER_ERROR: broken",
                "finish back", "finish usb1", "failed broken");
        assertEquals("usb1 FAILED", phases());
        assertEquals(RecordingState.Phase.PHASE_FAILED, sum.getPhase());
        assertEquals("broken", sum.getError().getMessage());
        brokenCameras.clear();
        brokenRecorders.add("usb2");
        startAll("usb1", "usb2");
        assertEquals("usb2 FAILED", phases());
        assertTrue(service.isIdle());
        stop();
        assertEquals("", phases());
    }

    @Test
    public void aStopWhileStartingEndsAll() {
        slowStart = true;
        startAll("back", "usb1");
        log.clear();
        stop("usb1");
        expect("start INVALID_STATE: The recording was stopped before it was ready.", "finish back", "finish usb1", "stop ok");
        waiting.forEach(Runnable::run); // late answers of the closed files
        expect();
        assertEquals("", phases());
    }

    @Test
    public void refusesWhatDoesNotFit() {
        startAll("x");
        startAll("back", "back");
        start(camera("back", true), camera("usb1", true));
        startAll("back", "front");
        startAll("back", "front", "usb1", "usb2");
        cameras.unplugged.add("usb1");
        startAll("usb1");
        expect("start INVALID_ARGUMENT: This phone does not have that camera.",
                "start INVALID_ARGUMENT: A camera can be recorded only once at a time.",
                "start INVALID_ARGUMENT: Only one recording at a time can have sound.",
                "start UNSUPPORTED: This phone cannot run BACK and FRONT at the same time.",
                "start UNSUPPORTED: This phone records at most 3 cameras at the same time.",
                "start CAMERA_ERROR: USB1 is not connected.");
        start(camera("back", true));
        log.clear();
        start(camera("usb2", true));
        startAll("usb2", "back");
        startAll("front");
        expect("start INVALID_STATE: Another recording already has the sound.",
                "start INVALID_STATE: BACK is already recording.",
                "start INVALID_STATE: BACK is recording, and this phone cannot run FRONT at the same time. "
                        + "Stop that recording first.");
        cameras.limits = cameras.limits.toBuilder().setMaxRecordings(1).build();
        startAll("usb2");
        expect("start UNSUPPORTED: This phone records only one camera at a time.");
        assertEquals("back ON", phases());
    }

    @Test
    public void anUnpluggedCameraGoesOnInANewFile() {
        startAll("back", "usb1");
        log.clear();
        slowFinish = true;
        cameras.unplugged.add("usb1");
        service.onCameraFault(outputs.get("usb1"), BROKEN, true);
        expect("USB1 was unplugged. Its recording goes on when it is back.", "finish usb1");
        assertEquals("back ON, usb1 ON waiting", phases());
        assertFalse(service.isIdle());
        cameras.unplugged.clear();
        service.onCamerasChanged();
        expect(); // the old file is not closed yet
        waiting.remove(0).run();
        expect("file usb1 named", "attach usb1", "write usb1");
        assertEquals("back ON, usb1 ON", phases());
    }

    @Test
    public void aCameraThatWasGoneForAMomentGoesOnToo() {
        startAll("usb1");
        log.clear();
        service.onCameraFault(outputs.get("usb1"), BROKEN, true);
        expect("USB1 was unplugged. Its recording goes on when it is back.", "finish usb1", "file usb1 named",
                "attach usb1", "write usb1");
    }

    @Test
    public void whatRecordsTogetherSharesAFolder() throws InterruptedException {
        startAll("back", "usb1");
        Thread.sleep(1_100); // a folder that is made now would have another name
        service.onCameraFault(outputs.get("usb1"), BROKEN, true);
        stop("usb1");
        startAll("usb1");
        assertEquals(4, folders.size());
        assertEquals(1, new HashSet<>(folders).size());
        slowFinish = true;
        stop();
        cameras.limits = cameras.limits.toBuilder().setMaxRecordings(4).build();
        startAll("usb2"); // the others are still being closed
        assertEquals(5, folders.size());
        assertNotEquals(folders.get(0), folders.get(4));
    }

    @Test
    public void refusalsOfSeveralCamerasNameTheCamera() {
        start(camera("back", false), CameraRecording.newBuilder().setVideo(video("usb1", 24)).build());
        expect("start UNSUPPORTED: USB1: This camera cannot do 1280x720 at 24 fps.");
    }

    @Test
    public void aCameraThatFailsButIsThereEndsOnlyItsRecording() {
        startAll("back", "usb1");
        log.clear();
        Output old = outputs.get("usb1");
        service.onCameraFault(old, BROKEN, false);
        service.onCameraFault(old, BROKEN, false);
        expect("finish usb1", "failed broken");
        assertEquals("back ON, usb1 FAILED", phases());
        assertEquals(RecordingState.Phase.PHASE_ON, sum.getPhase());
    }

    @Test
    public void shutdownEndsAlsoTheOneThatWaits() {
        startAll("back", "usb1");
        cameras.unplugged.add("usb1");
        service.onCameraFault(outputs.get("usb1"), BROKEN, true);
        service.shutdown();
        assertTrue(service.isIdle());
        assertEquals("", phases());
    }

    @Test
    public void theSumHasTheFirstVideoAndTheEarliestStart() {
        assertEquals(RecordingState.Phase.PHASE_OFF, RecordingService.sum(List.of()).getPhase());
        RecordingState sum = RecordingService.sum(List.of(
                state("back", RecordingState.Phase.PHASE_FAILED, 10), state("usb1", RecordingState.Phase.PHASE_STARTING, 0),
                state("usb2", RecordingState.Phase.PHASE_ON, 30), state("front", RecordingState.Phase.PHASE_STOPPING, 20)));
        assertEquals(RecordingState.newBuilder().setPhase(RecordingState.Phase.PHASE_ON).setVideo(video("usb1", 30))
                .setStartedAtMs(20).build(), sum);
    }

    private static CameraRecordingState state(String id, RecordingState.Phase phase, long startedAtMs) {
        return CameraRecordingState.newBuilder().setCameraId(id).setState(RecordingState.newBuilder().setPhase(phase)
                .setVideo(video(id, 30)).setStartedAtMs(startedAtMs)).build();
    }
}
