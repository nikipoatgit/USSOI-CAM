package ussoi.ws;

import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.device.Peer;
import ussoi.v1.Envelope;

/**
 * Turns frames into envelopes for a phone or a browser. {@code WebSocketUpgradeHandler} makes one for each control
 * socket and connects it to the session of the phone, after it has checked the protocol version.
 */
public final class ControlSocket extends SocketHandler {
    /**
     * Receives the events of one socket, on its event loop: {@code opened} first, then messages, {@code closed} last.
     */
    public interface Endpoint {
        void opened(Peer peer);

        void received(Peer peer, Envelope envelope);

        void closed(Peer peer);
    }

    /** The other end of the socket. It may be used from any thread. */
    private record ChannelPeer(Channel channel) implements Peer {
        @Override
        public void send(byte[] envelope) {
            if (!channel.isActive() || closing(channel)) return;
            // Dropping one message would leave a wrong picture. A new connection starts with a full snapshot.
            if (!channel.isWritable()) {
                close(CloseCode.TOO_SLOW, "connection too slow");
                return;
            }
            channel.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(envelope)));
        }

        @Override
        public void close(int code, String reason) {
            SocketHandler.close(channel, code, reason);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ControlSocket.class);

    private final Endpoint endpoint;
    private final int protocol;
    private Peer peer;

    /** @param protocol the version the peer has named when it connected; all its messages must carry the same */
    public ControlSocket(Endpoint endpoint, int protocol) {
        this.endpoint = endpoint;
        this.protocol = protocol;
    }

    @Override
    protected void opened(Channel channel) {
        channel.config().setWriteBufferWaterMark(new WriteBufferWaterMark(256 * 1024, 1024 * 1024));
        peer = new ChannelPeer(channel);
        endpoint.opened(peer);
    }

    @Override
    protected void received(Channel channel, ByteBuf payload) {
        Envelope envelope;
        try {
            envelope = Envelope.parseFrom(payload.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            log.warn("closing a control socket that sent something other than an Envelope");
            peer.close(CloseCode.PROTOCOL_ERROR, "not a valid message");
            return;
        }
        if (envelope.getProtocolVersion() != protocol) {
            log.warn("closing a control socket with protocol version {}", envelope.getProtocolVersion());
            peer.close(CloseCode.WRONG_VERSION, "another protocol version than " + protocol);
            return;
        }
        endpoint.received(peer, envelope);
    }

    @Override
    protected void closed(Channel channel) {
        endpoint.closed(peer);
    }
}
