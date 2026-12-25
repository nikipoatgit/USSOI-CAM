package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import ussoi.ws.SocketHandler;

/**
 * One WebSocket on a tunnel, of a phone or of a serial tool. {@link ussoi.http.WebSocketUpgradeHandler} creates it
 * after its checks. The work is done by the {@link Tunnel}.
 */
public final class TunnelSocket extends SocketHandler {
    /** Who is at the other end: the phone, a serial tool that may write, or one that only reads. */
    public enum Mode { PHONE, CONTROL, LISTEN }

    private final Tunnel tunnel;
    private final Mode mode;
    private final String userId;
    /** The link this socket is a path of, or null if it carries raw bytes. */
    private final String linkId;
    private SwitchedStream.Channel path;

    /**
     * Creates the socket for one end of a tunnel.
     *
     * @param userId the owner of the token, or {@code null} for a phone
     */
    public TunnelSocket(Tunnel tunnel, Mode mode, String userId) {
        this.tunnel = tunnel;
        this.mode = mode;
        this.userId = userId;
        this.linkId = null;
    }

    /** Creates the socket of a phone that is one path of a link and carries packets. It needs whole messages. */
    public TunnelSocket(Tunnel tunnel, String linkId) {
        this.tunnel = tunnel;
        this.mode = Mode.PHONE;
        this.userId = null;
        this.linkId = linkId;
    }

    @Override
    protected void opened(Channel channel) {
        channel.attr(Tunnel.OWNER).set(userId);
        answerUnreadPings(channel);
        if (linkId != null) {
            path = packet -> channel.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(packet)));
            tunnel.withLink(linkId, link -> link.webSocketOpened(channel, path));
            return;
        }
        switch (mode) {
            case PHONE -> tunnel.attachPhone(channel);
            case CONTROL -> tunnel.attachController(channel);
            case LISTEN -> tunnel.attachListener(channel);
        }
    }

    /** Passes the bytes to the tunnel. What a listener sends is ignored. */
    @Override
    protected void received(Channel channel, ByteBuf payload) {
        if (linkId != null) {
            byte[] packet = ByteBufUtil.getBytes(payload);
            tunnel.ifLink(linkId, link -> link.received(SwitchedStream.Path.WEBSOCKET, path, packet));
        } else if (mode != Mode.LISTEN) tunnel.received(channel, payload.retain());
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        tunnel.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    protected void closed(Channel channel) {
        if (linkId != null) tunnel.ifLink(linkId, link -> link.webSocketClosed(path));
        else tunnel.detach(channel);
    }
}
