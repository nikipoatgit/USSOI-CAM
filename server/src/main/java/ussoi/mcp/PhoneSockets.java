package ussoi.mcp;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import ussoi.relay.RelaySocket;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The sockets that phones open for an AI agent: a shell, folders, a file or a picture. Here the server itself is the
 * other end, where an admin has a browser. {@link PhoneAccess} uses it. Methods may be called from any thread.
 */
public final class PhoneSockets {
    /** One end. Its methods are called on the event loop of the socket, one after the other. */
    abstract static class End implements RelaySocket.Target {
        private volatile Channel channel;
        private volatile boolean over;

        /** The phone has opened the socket. */
        protected void opened() {}

        /** One whole message. */
        protected abstract void received(byte[] message);

        /** The phone closed the socket. Also called after {@link #close}. */
        protected abstract void ended();

        final void send(byte[] message) {
            Channel to = channel;
            if (to != null) to.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(message)));
        }

        /** Nothing is received after this. */
        final void close() {
            over = true;
            Channel open = channel;
            if (open != null) SocketHandler.close(open, CloseCode.NORMAL, "done");
        }

        @Override
        public final void attach(Channel opened, boolean isPhone) {
            if (over || channel != null) {
                SocketHandler.close(opened, CloseCode.UNKNOWN_TARGET, "This has ended.");
                return;
            }
            channel = opened;
            if (over) close();  // it was closed at the same moment
            else opened();
        }

        @Override
        public final void received(Channel from, ByteBuf payload) {
            if (!over && from == channel) received(ByteBufUtil.getBytes(payload));
        }

        @Override
        public final void detach(Channel closed) {
            if (closed == channel) ended();
        }

        @Override
        public final void writabilityChanged() {}
    }

    private record Entry(String deviceId, End end) {}

    private final Map<String, Entry> open = new ConcurrentHashMap<>();

    /** Call it before the phone is asked, because the phone opens its socket before it answers. */
    void expect(String id, String deviceId, End end) {
        open.put(id, new Entry(deviceId, end));
    }

    /** Closes the socket, if there is one, and forgets the id. */
    void close(String id) {
        Entry entry = open.remove(id);
        if (entry != null) entry.end.close();
    }

    /** Finds the end for the socket of a phone. Empty if the id is not known or belongs to another phone. */
    public Optional<RelaySocket.Target> ofPhone(String id, String deviceId) {
        return Optional.ofNullable(open.get(id)).filter(entry -> entry.deviceId.equals(deviceId)).map(Entry::end);
    }
}
