package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import okio.ByteString;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Envelope;
import ussoi.v1.Signal;

/** Sends messages to the server and keeps those that must survive a lost connection. Control thread only. */
final class Outbox {

    static final int MAX_EVENTS = 20;

    private final BooleanSupplier online;
    private final Predicate<ByteString> connection;
    private final Deque<DeviceEvent> unsentEvents = new ArrayDeque<>();
    private final KeptSignals keptSignals = new KeptSignals();

    /** @param connection sends one message; false if there is no connection to take it */
    Outbox(BooleanSupplier online, Predicate<ByteString> connection) {
        this.online = online;
        this.connection = connection;
    }

    void send(Envelope.Builder envelope) {
        byte[] bytes = envelope.setProtocolVersion(Protocol.VERSION).build().toByteArray();
        if (!connection.test(ByteString.of(bytes))) {
            AppLog.w("session", envelope.getRequestId(), envelope.getBodyCase() + " not sent: no connection");
        }
    }

    /** Sends the event now or after the next connect. Only the newest ones are kept. */
    void sendEvent(DeviceEvent event) {
        if (online.getAsBoolean()) {
            send(Envelope.newBuilder().setDeviceEvent(event));
            return;
        }
        if (unsentEvents.size() == MAX_EVENTS) unsentEvents.poll();
        unsentEvents.add(event);
    }

    void sendSignal(String peerId, Signal signal) {
        Envelope.Builder envelope = Envelope.newBuilder().setPeerId(peerId).setSignal(signal);
        boolean now = online.getAsBoolean();
        keptSignals.add(envelope, now);
        if (now) send(envelope);
    }

    /** The peer connection that the kept signals belong to is gone. */
    void forgetSignals() {
        keptSignals.clear();
    }

    /** Sends what was kept, over a new connection. */
    void sendKept() {
        keptSignals.takeForNewConnection().forEach(this::send);
        while (!unsentEvents.isEmpty()) send(Envelope.newBuilder().setDeviceEvent(unsentEvents.poll()));
    }
}
