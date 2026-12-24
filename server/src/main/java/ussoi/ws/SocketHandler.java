package ussoi.ws;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/** What every WebSocket does: heartbeat, close, and one closed() for each opened(). */
public abstract class SocketHandler extends SimpleChannelInboundHandler<WebSocketFrame> {
    public static final int SILENCE_LIMIT_S = 25;
    private static final int PING_INTERVAL_S = 10;
    private static final int PONG_INTERVAL_S = 4;
    private static final int CLOSE_GRACE_S = 3;
    private static final Logger log = LoggerFactory.getLogger("ussoi.Socket");

    private static final AttributeKey<Boolean> CLOSING = AttributeKey.valueOf("ussoi.closing");

    private boolean open;

    protected abstract void opened(Channel channel);

    /** Payload of a data frame. It is released after the call; retain it to keep it. */
    protected abstract void received(Channel channel, ByteBuf payload);

    protected abstract void closed(Channel channel);

    /** Called once the handshake response is on its way. */
    public final void start(ChannelHandlerContext ctx) {
        if (!ctx.channel().isActive()) return;
        open = true;
        opened(ctx.channel());
        ping(ctx);
    }

    private void ping(ChannelHandlerContext ctx) {
        if (!ctx.channel().isActive()) return;
        ctx.writeAndFlush(new PingWebSocketFrame());
        ctx.executor().schedule(() -> ping(ctx), PING_INTERVAL_S, TimeUnit.SECONDS);
    }

    /**
     * For sockets that are paused or full of data: the peer's own pings then wait unread, and an OkHttp client
     * gives up after 10 s without a pong. It accepts a pong it has not asked for.
     */
    protected static void answerUnreadPings(Channel channel) {
        if (!channel.isActive() || closing(channel)) return;
        channel.writeAndFlush(new PongWebSocketFrame());
        channel.eventLoop().schedule(() -> answerUnreadPings(channel), PONG_INTERVAL_S, TimeUnit.SECONDS);
    }

    @Override
    protected final void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
        switch (frame) {
            case PingWebSocketFrame ping -> ctx.writeAndFlush(new PongWebSocketFrame(ping.content().retain()));
            case PongWebSocketFrame ignored -> { }
            case CloseWebSocketFrame ignored -> {
                if (closing(ctx.channel())) ctx.close();
                else ctx.writeAndFlush(new CloseWebSocketFrame(1000, "")).addListener(ChannelFutureListener.CLOSE);
            }
            default -> {
                if (open && !closing(ctx.channel())) received(ctx.channel(), frame.content());
            }
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (!open) return;
        open = false;
        closed(ctx.channel());
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
        // A socket paused for backpressure is silent because we do not read it.
        if (event instanceof IdleStateEvent && ctx.channel().config().isAutoRead()) {
            close(ctx.channel(), CloseCode.HEARTBEAT_LOST, "no sign of life for " + SILENCE_LIMIT_S + " s");
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("socket error: {}", cause.toString());
        ctx.close();
    }

    /**
     * May be called from any thread. Waits a moment for the peer to answer: closing at once while it is still
     * sending would reset the connection, and the peer might never see the code.
     */
    public static void close(Channel channel, int code, String reason) {
        if (!channel.isActive() || channel.attr(CLOSING).getAndSet(true) != null) return;
        channel.writeAndFlush(new CloseWebSocketFrame(code, reason));
        channel.eventLoop().schedule(() -> channel.close(), CLOSE_GRACE_S, TimeUnit.SECONDS);
    }

    public static boolean closing(Channel channel) {
        return channel.attr(CLOSING).get() != null;
    }
}
