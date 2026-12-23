package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import ussoi.ws.SocketHandler;

import java.util.concurrent.TimeUnit;

/** One socket on a tunnel. */
public final class TunnelSocket extends SocketHandler {
    public enum Mode { PHONE, CONTROL, LISTEN }

    private static final int PONG_INTERVAL_S = 4;

    private final Tunnel tunnel;
    private final Mode mode;
    private final String userId;

    /** userId is the owner of the token, or null for a phone. */
    public TunnelSocket(Tunnel tunnel, Mode mode, String userId) {
        this.tunnel = tunnel;
        this.mode = mode;
        this.userId = userId;
    }

    @Override
    protected void opened(Channel channel) {
        channel.attr(Tunnel.OWNER).set(userId);
        answerUnreadPings(channel);
        switch (mode) {
            case PHONE -> tunnel.attachPhone(channel);
            case CONTROL -> tunnel.attachController(channel);
            case LISTEN -> tunnel.attachListener(channel);
        }
    }

    /**
     * The peer's own pings wait unread behind serial data, or while its socket is paused, and an OkHttp client
     * gives up after 10 s without a pong. It accepts a pong it has not asked for.
     */
    private static void answerUnreadPings(Channel channel) {
        if (!channel.isActive() || closing(channel)) return;
        channel.writeAndFlush(new PongWebSocketFrame());
        channel.eventLoop().schedule(() -> answerUnreadPings(channel), PONG_INTERVAL_S, TimeUnit.SECONDS);
    }

    @Override
    protected void received(Channel channel, ByteBuf payload) {
        if (mode != Mode.LISTEN) tunnel.received(channel, payload.retain());
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        tunnel.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    protected void closed(Channel channel) {
        tunnel.detach(channel);
    }
}
