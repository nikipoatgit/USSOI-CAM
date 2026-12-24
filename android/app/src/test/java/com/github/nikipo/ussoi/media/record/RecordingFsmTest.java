package com.github.nikipo.ussoi.media.record;

import static org.junit.Assert.assertEquals;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.record.RecordingFsm.State;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

public class RecordingFsmTest {
    private static final Error STORAGE = MediaException.error(ErrorCode.ERROR_CODE_STORAGE_ERROR, "x");

    private final List<String> log = new ArrayList<>();
    private final RecordingFsm fsm = new RecordingFsm(new RecordingFsm.Actions() {
        @Override
        public void open() {
            log.add("open");
        }

        @Override
        public void close() {
            log.add("close");
        }

        @Override
        public void onStateChanged() {
        }
    });

    @Before
    public void quiet() {
        MediaLog.setSink((priority, component, requestId, message, cause) -> { });
    }

    private void start() {
        fsm.start("r1", error -> log.add("start " + text(error)));
    }

    private void stop() {
        fsm.stop("r2", error -> log.add("stop " + text(error)));
    }

    private static String text(Error error) {
        return error == null ? "ok" : error.getCode().name().replace("ERROR_CODE_", "");
    }

    private void expect(State state, String... entries) {
        assertEquals(List.of(entries), log);
        assertEquals(state, fsm.state());
        log.clear();
    }

    @Test
    public void stopAnswersAfterTheFileIsClosed() {
        start();
        expect(State.STARTING, "open");
        fsm.opened();
        expect(State.ON, "start ok");
        start();
        expect(State.ON, "start INVALID_STATE");
        stop();
        expect(State.STOPPING, "close");
        start();
        expect(State.STOPPING, "start BUSY");
        fsm.closed(null);
        expect(State.OFF, "stop ok");
    }

    @Test
    public void stopWinsWhileStarting() {
        start();
        stop();
        fsm.opened();
        fsm.closed(null);
        expect(State.OFF, "open", "start INVALID_STATE", "close", "stop ok");
    }

    @Test
    public void failureStillFinalisesTheFile() {
        start();
        fsm.opened();
        fsm.fail(MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "x"));
        fsm.fail(STORAGE);
        expect(State.STOPPING, "open", "start ok", "close");
        fsm.closed(STORAGE);
        expect(State.FAILED);
        assertEquals(ErrorCode.ERROR_CODE_CAMERA_ERROR, fsm.error().getCode());
        start();
        expect(State.STARTING, "open");
    }

    @Test
    public void aFileThatCannotBeFinalisedIsNotReportedAsStopped() {
        start();
        fsm.opened();
        stop();
        fsm.closed(STORAGE);
        expect(State.FAILED, "open", "start ok", "close", "stop STORAGE_ERROR");
        stop();
        expect(State.OFF, "stop ok");
    }

    @Test
    public void shutdownFinalises() {
        fsm.shutdown();
        expect(State.OFF);
        start();
        fsm.opened();
        fsm.shutdown();
        fsm.closed(null);
        expect(State.OFF, "open", "start ok", "close");
    }
}
