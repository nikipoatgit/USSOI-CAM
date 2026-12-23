package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Raw serial bytes between one phone and one controller, copied to listeners. State belongs to one event loop.
 * When one side cannot keep up the other side is not read, so TCP slows it down and no byte is lost.
 */
public final class Tunnel {
    public enum State { IDLE, PHONE_ONLY, CONTROLLER_ONLY, LINKED }

    /** The user whose token opened a serial tool's socket. */
    static final AttributeKey<String> OWNER = AttributeKey.valueOf("ussoi.tunnel.owner");

    private static final WriteBufferWaterMark RELAY_BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);
    private static final WriteBufferWaterMark LISTENER_BUFFER = new WriteBufferWaterMark(256 * 1024, 1024 * 1024);
    private static final Logger log = LoggerFactory.getLogger(Tunnel.class);

    private final String label;
    private final EventExecutor loop;
    private final Set<Channel> listeners = new LinkedHashSet<>();
    private Channel phone;
    private Channel controller;
    private State state = State.IDLE;
    private volatile Usage usage = new Usage(false, 0, 0);

    public record Usage(boolean phoneConnected, int controllers, int listeners) {}

    Tunnel(String label, EventExecutor loop) {
        this.label = label;
        this.loop = loop;
    }

    public Usage usage() {
        return usage;
    }

    void attachPhone(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> {
            Channel old = phone;
            phone = channel;
            replace(old);
            refresh("phone connected");
        });
    }

    void attachController(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> {
            Channel old = controller;
            controller = channel;
            replace(old);
            refresh("controller connected");
        });
    }

    void attachListener(Channel channel) {
        channel.config().setWriteBufferWaterMark(LISTENER_BUFFER);
        loop.execute(() -> {
            listeners.add(channel);
            refresh("listener connected");
        });
    }

    void detach(Channel channel) {
        loop.execute(() -> {
            if (channel == phone) phone = null;
            else if (channel == controller) controller = null;
            else if (!listeners.remove(channel)) return;
            refresh("disconnected");
        });
    }

    /** Takes over one reference to the bytes. */
    void received(Channel from, ByteBuf bytes) {
        loop.execute(() -> {
            try {
                if (from == phone) {
                    if (controller != null && !SocketHandler.closing(controller)) forward(controller, bytes);
                    for (Channel listener : listeners) copyToListener(listener, bytes);
                } else if (from == controller && phone != null) {
                    // Without a phone the bytes are discarded: a flight controller must not get old commands later.
                    forward(phone, bytes);
                }
                applyBackpressure();
            } finally {
                bytes.release();
            }
        });
    }

    void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    void deviceRemoved() {
        String reason = "this device was removed";
        loop.execute(() -> {
            if (phone != null) SocketHandler.close(phone, CloseCode.LOGIN_AGAIN, reason);
            if (controller != null) SocketHandler.close(controller, CloseCode.UNKNOWN_TARGET, reason);
            for (Channel listener : listeners) SocketHandler.close(listener, CloseCode.UNKNOWN_TARGET, reason);
        });
    }

    void closeUser(String userId) {
        loop.execute(() -> {
            if (controller != null) closeIfOwned(controller, userId);
            for (Channel listener : listeners) closeIfOwned(listener, userId);
        });
    }

    private static void closeIfOwned(Channel tool, String userId) {
        if (userId.equals(tool.attr(OWNER).get())) {
            SocketHandler.close(tool, CloseCode.UNKNOWN_TARGET, "this address is no longer valid");
        }
    }

    private static void replace(Channel old) {
        if (old == null) return;
        old.config().setAutoRead(true);
        SocketHandler.close(old, CloseCode.REPLACED, "replaced by a newer connection");
    }

    private static void forward(Channel to, ByteBuf bytes) {
        to.writeAndFlush(new BinaryWebSocketFrame(bytes.retainedDuplicate()));
    }

    private void copyToListener(Channel listener, ByteBuf bytes) {
        if (!listener.isActive() || SocketHandler.closing(listener)) return;
        if (listener.isWritable()) {
            forward(listener, bytes);
        } else {
            log.warn("{}: listener is too slow, disconnecting it", label);
            // The buffer is full, so a close frame would wait behind it.
            listener.close();
        }
    }

    private void applyBackpressure() {
        if (phone != null) phone.config().setAutoRead(controller == null || controller.isWritable());
        if (controller != null) controller.config().setAutoRead(phone == null || phone.isWritable());
    }

    private void refresh(String reason) {
        applyBackpressure();
        usage = new Usage(phone != null, controller == null ? 0 : 1, listeners.size());
        State next = phone == null
                ? (controller == null ? State.IDLE : State.CONTROLLER_ONLY)
                : (controller == null ? State.PHONE_ONLY : State.LINKED);
        if (next == state) return;
        log.info("{}: {} -> {} ({})", label, state, next, reason);
        state = next;
    }
}
