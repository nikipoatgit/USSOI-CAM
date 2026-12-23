package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.InvalidProtocolBufferException;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import okio.ByteString;
import ussoi.v1.Envelope;
import ussoi.v1.Signal;

public class OutboxTest {

    private final List<Envelope> sent = new ArrayList<>();
    private boolean online;
    private final Outbox outbox = new Outbox(() -> online, this::take);

    private boolean take(ByteString bytes) {
        try {
            return sent.add(Envelope.parseFrom(bytes.toByteArray()));
        } catch (InvalidProtocolBufferException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void keepsTheNewestEventsWhileOfflineAndSendsThemOnce() {
        for (int i = 0; i <= Outbox.MAX_EVENTS; i++) outbox.sendEvent(Protocol.warning("test", "", "e" + i));
        assertTrue(sent.isEmpty());
        online = true;
        outbox.sendKept();
        outbox.sendKept();
        assertEquals(Outbox.MAX_EVENTS, sent.size());
        assertEquals("e1", sent.get(0).getDeviceEvent().getMessage());
        assertEquals(Protocol.VERSION, sent.get(0).getProtocolVersion());
    }

    @Test
    public void anAnswerMadeOfflineIsSentAfterTheReconnect() {
        outbox.sendSignal("p1", Signal.newBuilder().setAnswerSdp("answer").build());
        assertTrue(sent.isEmpty());
        online = true;
        outbox.sendKept();
        assertEquals(1, sent.size());
        assertEquals("p1", sent.get(0).getPeerId());
    }

    @Test
    public void forgottenSignalsAreNotSent() {
        outbox.sendSignal("p1", Signal.newBuilder().setAnswerSdp("answer").build());
        outbox.forgetSignals();
        outbox.sendKept();
        assertTrue(sent.isEmpty());
    }
}
