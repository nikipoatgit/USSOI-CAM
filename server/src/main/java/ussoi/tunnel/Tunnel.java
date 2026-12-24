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
 * Raw serial bytes between one phone and one controller, copied to listeners. A controller is a serial tool that may
 * write, a listener one that only reads.
 *
 * <p>{@link TunnelRegistry} creates it. State belongs to one event loop, and all methods may be called from any thread.
 * When one side cannot keep up the other side is not read, so TCP slows it down and no byte is lost. A slow listener is
 * disconnected instead.
 */
public final class Tunnel {
    /** Which of the two sides are connected. Listeners do not count. Used for the log. */
    public enum State { IDLE, PHONE_ONLY, CONTROLLER_ONLY, LINKED }

    /** The user whose token opened a serial tool's socket. Not set for a phone. */
    static final AttributeKey<String> OWNER = AttributeKey.valueOf("ussoi.tunnel.owner");

    /** How much may wait for the phone or the controller before the other is no longer read. */
    private static final WriteBufferWaterMark RELAY_BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);
    /** How much may wait for a listener before it is disconnected. */
    private static final WriteBufferWaterMark LISTENER_BUFFER = new WriteBufferWaterMark(256 * 1024, 1024 * 1024);
    private static final Logger log = LoggerFactory.getLogger(Tunnel.class);

    /** Phone and tunnel id, for the log. */
    private final String label;
    private final EventExecutor loop;
    private final Set<Channel> listeners = new LinkedHashSet<>();
    private Channel phone;
    private Channel controller;
    private State state = State.IDLE;
    /** Copy of the connections that other threads may read. */
    private volatile Usage usage = new Usage(false, 0, 0);

    /**
     * Who is connected.
     *
     * @param controllers 0 or 1
     */
    public record Usage(boolean phoneConnected, int controllers, int listeners) {}

    Tunnel(String label, EventExecutor loop) {
        this.label = label;
        this.loop = loop;
    }

    /** The connections at this moment. May be called from any thread. */
    public Usage usage() {
        return usage;
    }

    /** Joins the socket of the phone. It replaces an older one. */
    void attachPhone(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> {
            Channel old = phone;
            phone = channel;
            replace(old);
            refresh("phone connected");
        });
    }

    /** Joins a serial tool that may write. It replaces an older one. */
    void attachController(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> {
            Channel old = controller;
            controller = channel;
            replace(old);
            refresh("controller connected");
        });
    }

    /** Joins a serial tool that only reads. There may be any number. */
    void attachListener(Channel channel) {
        channel.config().setWriteBufferWaterMark(LISTENER_BUFFER);
        loop.execute(() -> {
            listeners.add(channel);
            refresh("listener connected");
        });
    }

    /** A socket closed. One that was already replaced is ignored. */
    void detach(Channel channel) {
        loop.execute(() -> {
            if (channel == phone) phone = null;
            else if (channel == controller) controller = null;
            else if (!listeners.remove(channel)) return;
            refresh("disconnected");
        });
    }

    /**
     * Passes on bytes of the phone or the controller. Those of a replaced socket are thrown away.
     *
     * @param bytes the tunnel takes over one reference
     */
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

    /** Call it when a socket of this tunnel can take more bytes again, or no longer. */
    void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    /** Closes all sockets, because the phone was removed. */
    void deviceRemoved() {
        String reason = "this device was removed";
        loop.execute(() -> {
            if (phone != null) SocketHandler.close(phone, CloseCode.LOGIN_AGAIN, reason);
            if (controller != null) SocketHandler.close(controller, CloseCode.UNKNOWN_TARGET, reason);
            for (Channel listener : listeners) SocketHandler.close(listener, CloseCode.UNKNOWN_TARGET, reason);
        });
    }

    /** Closes the serial tools that this user opened. */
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

    /** Closes a replaced socket. It is read again, to see the answer to the close. */
    private static void replace(Channel old) {
        if (old == null) return;
        old.config().setAutoRead(true);
        SocketHandler.close(old, CloseCode.REPLACED, "replaced by a newer connection");
    }

    /** Sends the bytes without a copy. The caller keeps its own reference. */
    private static void forward(Channel to, ByteBuf bytes) {
        to.writeAndFlush(new BinaryWebSocketFrame(bytes.retainedDuplicate()));
    }

    /** Sends the bytes to a listener, or disconnects it if it is too slow. It must never slow down the phone. */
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

    /** Reads the phone and the controller only while the other one is missing or can take more. */
    private void applyBackpressure() {
        if (phone != null) phone.config().setAutoRead(controller == null || controller.isWritable());
        if (controller != null) controller.config().setAutoRead(phone == null || phone.isWritable());
    }

    /**
     * Updates backpressure, usage and state after a socket came or went.
     *
     * @param reason why, for the log
     */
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
