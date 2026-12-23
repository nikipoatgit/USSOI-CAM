package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.logging.AppLog;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import okio.ByteString;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Envelope;
import ussoi.v1.Signal;
import ussoi.v1.Telemetry;

/** Sends messages to the server and keeps those that must survive a lost connection. Control thread only. */
final class Outbox {

    static final int MAX_EVENTS = 20;

    private final BooleanSupplier online;
    private final Predicate<ByteString> connection;
    private final LongSupplier queuedBytes;
    private final Deque<DeviceEvent> unsentEvents = new ArrayDeque<>();
    private final KeptSignals keptSignals = new KeptSignals();

    /**
     * @param connection  sends one message; false if there is no connection to take it
     * @param queuedBytes what the network has not taken yet
     */
    Outbox(BooleanSupplier online, Predicate<ByteString> connection, LongSupplier queuedBytes) {
        this.online = online;
        this.connection = connection;
        this.queuedBytes = queuedBytes;
    }

    void send(Envelope.Builder envelope) {
        byte[] bytes = envelope.setProtocolVersion(Protocol.VERSION).build().toByteArray();
        if (!connection.test(ByteString.of(bytes))) {
            AppLog.w("session", envelope.getRequestId(), envelope.getBodyCase() + " not sent: no connection");
        }
    }

    /**
     * Leaves the reading out while older messages still wait. On a very slow network old readings would otherwise
     * pile up, delay everything behind them and arrive late; the next reading is newer anyway.
     */
    void sendTelemetry(Telemetry telemetry) {
        if (queuedBytes.getAsLong() == 0) send(Envelope.newBuilder().setTelemetry(telemetry));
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
