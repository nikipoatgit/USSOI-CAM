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
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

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

    /** The connection to the phone, seen from its tunnel. Called on the event loop of the tunnel only. */
    interface PhoneSide {
        /** False while bytes for the phone would only wait for a path. */
        boolean isConnected();

        /** Sends bytes to the phone. The caller keeps its own reference. */
        void send(ByteBuf bytes);

        /** False if so much waits already that the controller must not be read. */
        boolean isWritable();

        /** Whether the bytes of the phone may come. If not, the phone has to slow down. */
        void setReading(boolean reading);

        void close(int code, String reason);
    }

    /**
     * One WebSocket with the raw bytes.
     *
     * @param channel two objects for the same one are equal
     */
    private record RawPhone(Channel channel) implements PhoneSide {
        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public void send(ByteBuf bytes) {
            forward(channel, bytes);
        }

        @Override
        public boolean isWritable() {
            return channel.isWritable();
        }

        @Override
        public void setReading(boolean reading) {
            channel.config().setAutoRead(reading);
        }

        /** It is read again, to see the answer to the close. */
        @Override
        public void close(int code, String reason) {
            channel.config().setAutoRead(true);
            SocketHandler.close(channel, code, reason);
        }
    }

    /** A program that controls over UDP. It has no connection, so {@code ToolPorts} decides when it is gone. */
    interface DatagramTool {
        /** Sends bytes to the program. The caller keeps its own reference. Event loop only. */
        void send(ByteBuf bytes);
    }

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
    /** Null while the phone has no connection. */
    private PhoneSide phone;
    private Channel controller;
    /** The program that controls over UDP, or null. Never set together with {@link #controller}. */
    private DatagramTool datagramTool;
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

    /** Joins a socket of the phone that carries the raw bytes alone. It replaces an older connection. */
    void attachPhone(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> setPhone(new RawPhone(channel)));
    }

    /**
     * Does something with the phone's link of this id, on the event loop. A new id makes a new link, which replaces an
     * older connection.
     */
    void withLink(String linkId, Consumer<PhoneLink> work) {
        loop.execute(() -> {
            if (!(phone instanceof PhoneLink link) || !link.id().equals(linkId)) setPhone(new PhoneLink(linkId, label, loop, this));
            work.accept((PhoneLink) phone);
        });
    }

    /** Does something with the link of this id if it still exists, on the event loop. */
    void ifLink(String linkId, Consumer<PhoneLink> work) {
        loop.execute(() -> {
            if (phone instanceof PhoneLink link && link.id().equals(linkId)) work.accept(link);
        });
    }

    /** A link found or lost its path, or can take more bytes again. Event loop only. */
    void linkChanged(PhoneLink link, String reason) {
        if (link == phone) refresh(reason);
    }

    /** A link has ended and closed its connections. Event loop only. */
    void linkEnded(PhoneLink link, String reason) {
        if (link != phone) return;
        phone = null;
        refresh(reason);
    }

    private void setPhone(PhoneSide next) {
        PhoneSide old = phone;
        phone = next;
        if (old != null) old.close(CloseCode.REPLACED, "replaced by a newer connection");
        refresh("phone connected");
    }

    /** Joins a serial tool that may write. It replaces an older one. */
    void attachController(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> setController(channel));
    }

    private void setController(Channel next) {
        Channel old = controller;
        controller = next;
        datagramTool = null;
        replace(old);
        refresh("controller connected");
    }

    /** Like {@link #attachController}, but does nothing if this one controls already. */
    void takeControl(Channel channel) {
        loop.execute(() -> {
            if (controller != channel && channel.isActive()) setController(channel);
        });
    }

    /** Joins a serial tool that may write, but only if there is none. */
    void attachControllerIfFree(Channel channel) {
        channel.config().setWriteBufferWaterMark(RELAY_BUFFER);
        loop.execute(() -> {
            if (controller != null || datagramTool != null || !channel.isActive()) return;
            controller = channel;
            refresh("controller connected");
        });
    }

    /**
     * Passes on a datagram of a program. The program controls from then on, unless one with a connection does.
     *
     * @param bytes the tunnel takes over one reference
     */
    void received(DatagramTool from, ByteBuf bytes) {
        loop.execute(() -> {
            try {
                if (controller != null) return;
                if (datagramTool != from) {
                    datagramTool = from;
                    refresh("controller connected over UDP");
                }
                // UDP cannot be slowed down, so what the phone cannot take now is lost.
                if (phone != null && phone.isConnected() && phone.isWritable()) phone.send(bytes);
            } finally {
                bytes.release();
            }
        });
    }

    /** The program behind this UDP port is gone. */
    void detach(DatagramTool tool) {
        loop.execute(() -> {
            if (datagramTool != tool) return;
            datagramTool = null;
            refresh("disconnected");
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
            if (phone instanceof RawPhone raw && raw.channel == channel) phone = null;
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
                if (phone instanceof RawPhone raw && raw.channel == from) {
                    toTools(bytes);
                } else if (from == controller && phone != null && phone.isConnected()) {
                    // Without a phone the bytes are discarded: a flight controller must not get old commands later.
                    phone.send(bytes);
                }
                applyBackpressure();
            } finally {
                bytes.release();
            }
        });
    }

    /** Passes on bytes that came over a link. Event loop only. The caller keeps its own reference. */
    void receivedFromLink(PhoneLink from, ByteBuf bytes) {
        if (from != phone) return;
        toTools(bytes);
        applyBackpressure();
    }

    private void toTools(ByteBuf bytes) {
        if (controller != null && !SocketHandler.closing(controller)) forward(controller, bytes);
        if (datagramTool != null) datagramTool.send(bytes);
        for (Channel listener : List.copyOf(listeners)) copyToListener(listener, bytes);
    }

    /** Call it when a socket of this tunnel can take more bytes again, or no longer. */
    void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    /** Closes all sockets, because the phone was removed. */
    void deviceRemoved() {
        String reason = "this device was removed";
        loop.execute(() -> {
            if (phone != null) phone.close(CloseCode.LOGIN_AGAIN, reason);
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
        if (phone != null) phone.setReading(controller == null || controller.isWritable());
        if (controller != null) controller.config().setAutoRead(phone == null || phone.isWritable());
    }

    /**
     * Updates backpressure, usage and state after a socket came or went.
     *
     * @param reason why, for the log
     */
    private void refresh(String reason) {
        applyBackpressure();
        boolean connected = phone != null && phone.isConnected();
        boolean controlled = controller != null || datagramTool != null;
        usage = new Usage(connected, controlled ? 1 : 0, listeners.size());
        State next = !connected
                ? (controlled ? State.CONTROLLER_ONLY : State.IDLE)
                : (controlled ? State.LINKED : State.PHONE_ONLY);
        if (next == state) return;
        log.info("{}: {} -> {} ({})", label, state, next, reason);
        state = next;
    }
}
