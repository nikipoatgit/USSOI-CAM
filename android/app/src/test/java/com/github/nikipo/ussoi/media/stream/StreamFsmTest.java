package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.stream.StreamFsm.State;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.StartStream;

public class StreamFsmTest {
    private final List<String> log = new ArrayList<>();
    private Runnable timerTask;
    private long timerDelay;
    private List<IceServer> openedWith;

    private final StreamFsm fsm = new StreamFsm(new StreamFsm.Actions() {
        @Override
        public void open(StreamFsm.Start start) {
            log.add("open " + start.peerId);
            openedWith = start.iceServers;
        }

        @Override
        public void close() {
            log.add("close");
        }

        @Override
        public void onStateChanged() {
        }
    }, new StreamFsm.Timer() {
        @Override
        public void start(long delayMs, Runnable task) {
            timerDelay = delayMs;
            timerTask = task;
        }

        @Override
        public void cancel() {
            timerTask = null;
        }
    });

    @Before
    public void quiet() {
        MediaLog.setSink((priority, component, requestId, message, cause) -> { });
    }

    private void start(String peer, boolean takeOver) {
        fsm.start(new StreamFsm.Start(peer, "r-" + peer, StartStream.newBuilder().setTakeOver(takeOver).build(),
                ice(peer), error -> log.add(peer + " start " + text(error))));
    }

    private static List<IceServer> ice(String peer) {
        return List.of(IceServer.newBuilder().addUrls("turn:" + peer + ".invalid").build());
    }

    private void stop(String peer) {
        fsm.stop(peer, "s-" + peer, error -> log.add(peer + " stop " + text(error)));
    }

    private static String text(Error error) {
        return error == null ? "ok" : error.getCode().name().replace("ERROR_CODE_", "");
    }

    private void expect(State state, String... entries) {
        assertEquals(List.of(entries), log);
        assertEquals(state, fsm.state());
        log.clear();
    }

    private void goLive(String peer) {
        start(peer, false);
        fsm.opened();
        fsm.connected();
        expect(State.LIVE, "open " + peer, peer + " start ok");
    }

    @Test
    public void startAnswersOnlyWhenReadyForThePeer() {
        start("a", false);
        expect(State.STARTING, "open a");
        fsm.opened();
        expect(State.WAITING_FOR_PEER, "a start ok");
        assertEquals(15_000, timerDelay);
        fsm.connected();
        expect(State.LIVE);
        assertNull(timerTask);
        stop("a");
        expect(State.STOPPING, "close");
        fsm.closed();
        expect(State.OFF, "a stop ok");
        assertNull(fsm.current());
    }

    @Test
    public void openFailureAnswersTheStartAndReleasesBeforeFailed() {
        start("a", false);
        fsm.fail(MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "x"));
        expect(State.STOPPING, "open a", "a start CAMERA_ERROR", "close");
        assertNull(fsm.error());
        fsm.closed();
        expect(State.FAILED);
        assertEquals(ErrorCode.ERROR_CODE_CAMERA_ERROR, fsm.error().getCode());
        start("b", false);
        expect(State.STARTING, "open b");
        assertNull(fsm.error());
    }

    @Test
    public void stopWinsOverAStartThatIsStillOpening() {
        start("a", false);
        stop("a");
        fsm.opened();
        expect(State.STOPPING, "open a", "a start INVALID_STATE", "close");
        fsm.closed();
        expect(State.OFF, "a stop ok");
    }

    @Test
    public void othersAreBusyWhileTheStreamIsOwned() {
        goLive("a");
        start("b", false);
        stop("b");
        expect(State.LIVE, "b start BUSY", "b stop BUSY");
        assertEquals(ErrorCode.ERROR_CODE_BUSY, fsm.refusal("b").getCode());
        assertNull(fsm.refusal("a"));
        start("a", false);
        expect(State.LIVE, "a start INVALID_STATE");
    }

    @Test
    public void requestsDuringTransitionsAreBusy() {
        start("a", false);
        start("a", false);
        expect(State.STARTING, "open a", "a start BUSY");
        assertEquals(ErrorCode.ERROR_CODE_BUSY, fsm.refusal("a").getCode());
        stop("a");
        log.clear();
        start("b", true);
        stop("a");
        expect(State.STOPPING, "b start BUSY");
        fsm.closed();
        expect(State.OFF, "a stop ok", "a stop ok");
    }

    @Test
    public void takeOverReleasesTheOldStreamFirst() {
        goLive("a");
        start("b", true);
        expect(State.STOPPING, "close");
        fsm.closed();
        expect(State.STARTING, "open b");
        assertEquals("b", fsm.current().peerId);
    }

    @Test
    public void takeOverKeepsTheIceServersOfEachStart() {
        goLive("a");
        start("b", true);
        assertEquals(ice("a"), fsm.current().iceServers);
        fsm.closed();
        assertEquals(ice("b"), openedWith);
        assertEquals(ice("b"), fsm.current().iceServers);
    }

    @Test
    public void takeOverIsDroppedWhenItsBrowserLeavesOrStops() {
        goLive("a");
        start("b", true);
        fsm.peerDisconnected("b");
        fsm.closed();
        expect(State.OFF, "close", "b start INVALID_STATE");
        goLive("a");
        start("b", true);
        stop("b");
        fsm.closed();
        expect(State.OFF, "close", "b start INVALID_STATE", "b stop ok");
    }

    @Test
    public void noConnectionInTimeFailsWithNoUdpPath() {
        start("a", false);
        fsm.opened();
        timerTask.run();
        fsm.closed();
        expect(State.FAILED, "open a", "a start ok", "close");
        assertEquals(ErrorCode.ERROR_CODE_NO_UDP_PATH, fsm.error().getCode());
        stop("b");
        expect(State.OFF, "b stop ok");
    }

    @Test
    public void disconnectedGetsTenSecondsToRecover() {
        goLive("a");
        fsm.disconnected();
        assertEquals(10_000, timerDelay);
        Runnable first = timerTask;
        fsm.disconnected();
        assertEquals(first, timerTask);
        fsm.connected();
        assertNull(timerTask);
        expect(State.LIVE);
        fsm.disconnected();
        timerTask.run();
        fsm.closed();
        expect(State.FAILED, "close");
        assertEquals(ErrorCode.ERROR_CODE_NO_UDP_PATH, fsm.error().getCode());
    }

    @Test
    public void iceFailureEndsTheStream() {
        goLive("a");
        fsm.connectionFailed();
        fsm.closed();
        expect(State.FAILED, "close");
    }

    @Test
    public void onlyTheOwnerLeavingStopsTheStream() {
        goLive("a");
        fsm.peerDisconnected("b");
        expect(State.LIVE);
        fsm.peerDisconnected("a");
        fsm.closed();
        expect(State.OFF, "close");
    }

    @Test
    public void lateEventsAreIgnored() {
        fsm.opened();
        fsm.connected();
        fsm.disconnected();
        fsm.connectionFailed();
        fsm.fail(MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "x"));
        fsm.closed();
        expect(State.OFF);
        stop("a");
        expect(State.OFF, "a stop ok");
    }

    @Test
    public void shutdownIgnoresOwnership() {
        goLive("a");
        start("b", true);
        fsm.shutdown();
        fsm.closed();
        expect(State.OFF, "close", "b start INVALID_STATE");
    }
}
