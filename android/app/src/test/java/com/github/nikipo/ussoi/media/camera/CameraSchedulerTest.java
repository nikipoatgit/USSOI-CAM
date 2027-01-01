package com.github.nikipo.ussoi.media.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.Surface;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Role;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/** The cameras are "back", "front" and "wide" of the phone, and "usb". Only back and front may run together. */
public class CameraSchedulerTest implements CameraRules, CameraScheduler.Engines {
    private final CameraCombinations combinations = new CameraCombinations(Set.of(Set.of("back", "front")));
    /** What the engines were told, and what the owners of outputs heard. */
    private final List<String> log = new ArrayList<>();
    private final Set<String> broken = new HashSet<>();
    private final Set<String> unplugged = new HashSet<>();
    /** Engines answer only when a test runs {@link #waiting}. */
    private boolean slow;
    private final List<Runnable> waiting = new ArrayList<>();
    private Error lastError;
    private final CameraScheduler scheduler = new CameraScheduler(this, this,
            (output, role, error) -> log.add("ended " + output.cameraId()));

    @Override
    public boolean isConnected(String cameraId) {
        return !unplugged.contains(cameraId);
    }

    @Override
    public boolean mayRunTogether(Collection<String> cameraIds) {
        List<String> builtIn = new ArrayList<>(cameraIds);
        builtIn.remove("usb");
        return combinations.allow(builtIn);
    }

    @Override
    public boolean isExternal(String cameraId) {
        return cameraId.startsWith("usb");
    }

    @Override
    public String label(String cameraId) {
        return cameraId;
    }

    @Override
    public void open(String cameraId, String requestId, Completion completion) {
        log.add("open " + cameraId);
        answer(cameraId, completion);
    }

    @Override
    public void attach(Role role, Output output, String requestId, Completion completion) {
        log.add("attach " + role + " " + output.cameraId());
        answer(output.cameraId(), completion);
    }

    @Override
    public void detach(Role role, String cameraId, String requestId, Runnable done) {
        log.add("detach " + role + " " + cameraId);
        done.run();
    }

    private void answer(String cameraId, Completion completion) {
        Error error = broken.contains(cameraId)
                ? MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "broken") : null;
        if (slow) waiting.add(() -> completion.done(error));
        else completion.done(error);
    }

    private static Output output(String cameraId) {
        return new Output(VideoConfig.newBuilder().setCameraId(cameraId).build(), false) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) {
                return null;
            }
        };
    }

    private Output attach(Role role, String cameraId) {
        Output output = output(cameraId);
        attach(role, null, List.of(output));
        return output;
    }

    private void attach(Role role, String from, List<Output> outputs) {
        scheduler.attach(role, outputs, from, "r", failures -> {
            log.add("failed " + failures.keySet());
            lastError = failures.isEmpty() ? null : failures.values().iterator().next();
        });
    }

    private void assertLog(String... expected) {
        assertEquals(List.of(expected), log);
        log.clear();
    }

    @Test
    public void camerasThatMayRunTogetherStayOpen() {
        attach(Role.RECORDING, "back");
        attach(Role.STREAM, "front");
        attach(Role.RECORDING, "usb");
        assertLog("attach RECORDING back", "failed []", "attach STREAM front", "failed []",
                "attach RECORDING usb", "failed []");
    }

    @Test
    public void aNewBuiltInCameraOpensTogetherWithTheOneThatStreams() {
        Output back = attach(Role.STREAM, "back");
        attach(Role.STREAM, "usb");
        log.clear();
        attach(Role.STREAM, "front");
        assertLog("detach STREAM back", "open back", "open front", "attach STREAM back", "attach STREAM front",
                "failed []");
        assertTrue(scheduler.ended(back, Role.STREAM));
    }

    @Test
    public void recordingAllWhileOneStreamsAlsoOpensThemTogether() {
        attach(Role.STREAM, "back");
        log.clear();
        attach(Role.RECORDING, null, List.of(output("back"), output("front")));
        assertLog("detach STREAM back", "open back", "open back", "open front", "attach STREAM back",
                "attach RECORDING back", "attach RECORDING front", "failed []");
    }

    @Test
    public void aCameraThatDoesNotOpenAgainIsReportedAndTheNewOneRuns() {
        attach(Role.STREAM, "back");
        log.clear();
        broken.add("back");
        attach(Role.STREAM, "front");
        assertLog("detach STREAM back", "open back", "open front", "attach STREAM back", "ended back",
                "attach STREAM front", "failed []");
    }

    @Test
    public void refusalsNameTheCameraInTheWay() {
        attach(Role.RECORDING, "back");
        attach(Role.STREAM, null, List.of(output("usb"), output("wide")));
        assertTrue(lastError.getMessage(), lastError.getMessage().startsWith("back is recording, and this phone cannot run wide "));
        attach(Role.STREAM, null, List.of(output("usb"), output("front"), output("wide")));
        assertEquals("This phone cannot run front and wide at the same time.", lastError.getMessage());
    }

    @Test
    public void aCameraInTheWayClosesFirstAndItsOwnerHears() {
        attach(Role.STREAM, "back");
        attach(Role.STREAM, "usb");
        log.clear();
        attach(Role.STREAM, "wide");
        assertLog("detach STREAM back", "attach STREAM wide", "failed []", "ended back");
    }

    @Test
    public void aCameraInTheWayComesBackAfterAFailure() {
        Output back = attach(Role.STREAM, "back");
        log.clear();
        broken.add("wide");
        attach(Role.STREAM, "wide");
        assertLog("detach STREAM back", "attach STREAM wide", "failed [wide]", "attach STREAM back");
        assertTrue(scheduler.ended(back, Role.STREAM));
    }

    @Test
    public void aRecordingIsNeverClosed() {
        attach(Role.STREAM, "back");
        attach(Role.RECORDING, "back");
        log.clear();
        attach(Role.STREAM, "wide");
        assertLog("failed [wide]");
        assertEquals(ErrorCode.ERROR_CODE_INVALID_STATE, lastError.getCode());
        attach(Role.STREAM, "back", List.of(output("wide")));
        assertLog("failed [wide]");
    }

    @Test
    public void switchingClosesTheOldCameraAlsoWhenBothMayRun() {
        attach(Role.STREAM, "back");
        log.clear();
        attach(Role.STREAM, "back", List.of(output("front")));
        assertLog("detach STREAM back", "attach STREAM front", "failed []");
        broken.add("usb");
        attach(Role.STREAM, "front", List.of(output("usb")));
        assertLog("detach STREAM front", "attach STREAM usb", "failed [usb]", "attach STREAM front");
    }

    @Test
    public void severalCamerasAllOpenBeforeTheFirstIsSetUp() {
        broken.add("front");
        unplugged.add("usb2");
        attach(Role.STREAM, null, List.of(output("back"), output("front"), output("usb"), output("usb2")));
        assertLog("open back", "open front", "open usb", "attach STREAM back", "attach STREAM usb",
                "failed [usb2, front]");
    }

    @Test
    public void camerasThatCannotRunTogetherAreRefusedBeforeAnythingCloses() {
        attach(Role.STREAM, "front");
        log.clear();
        attach(Role.RECORDING, null, List.of(output("back"), output("wide")));
        assertLog("failed [back, wide]");
        assertEquals(ErrorCode.ERROR_CODE_UNSUPPORTED, lastError.getCode());
    }

    @Test
    public void changesRunOneAfterTheOther() {
        slow = true;
        attach(Role.STREAM, "back");
        attach(Role.RECORDING, "usb");
        scheduler.detachAll(Role.STREAM, "r", () -> log.add("detached"));
        assertLog("attach STREAM back");
        waiting.remove(0).run();
        assertLog("failed []", "attach RECORDING usb");
        waiting.remove(0).run();
        assertLog("failed []", "detach STREAM back", "detached");
    }

    @Test
    public void aLostCameraIsReportedOnceAndCanComeBack() {
        Output first = attach(Role.RECORDING, "usb");
        unplugged.add("usb");
        assertTrue(scheduler.ended(first, Role.RECORDING));
        assertFalse(scheduler.ended(first, Role.RECORDING));
        attach(Role.RECORDING, "usb");
        assertEquals("usb is not connected.", lastError.getMessage());
        unplugged.clear();
        Output second = attach(Role.RECORDING, "usb");
        assertFalse(scheduler.ended(first, Role.RECORDING));
        assertTrue(scheduler.ended(second, Role.RECORDING));
    }

    @Test
    public void aPictureNeverClosesACamera() {
        attach(Role.STREAM, "back");
        log.clear();
        attach(Role.PICTURE, "wide");
        assertLog("failed [wide]");
        log.clear();
        attach(Role.PICTURE, "back");
        attach(Role.PICTURE, "front");
        assertLog("attach PICTURE back", "failed []", "attach PICTURE front", "failed []");
    }

    @Test
    public void aPictureGivesWayToAStream() {
        attach(Role.PICTURE, "wide");
        log.clear();
        attach(Role.STREAM, "back");
        assertLog("detach PICTURE wide", "ended wide", "attach STREAM back", "failed []");
    }
}
