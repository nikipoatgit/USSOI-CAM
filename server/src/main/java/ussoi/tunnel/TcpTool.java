package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * A program on the TCP port of a tunnel. It controls like one with a WebSocket: the tunnel writes frames, of which only
 * the content is sent, and a close frame ends the connection.
 *
 * <p>It replaces another program only once it has sent something. Otherwise everybody who looks whether the port is
 * open would interrupt the one that controls.
 */
final class TcpTool extends ChannelDuplexHandler {
    /**
     * How an HTTP request begins. Any web page can make the browser on this computer send one, with text of its
     * choice, and that must not reach the serial device.
     */
    private static final List<byte[]> HTTP = List.of("GET ", "POST ", "PUT ", "HEAD ", "OPTIONS ", "DELETE ", "PATCH ",
            "CONNECT ").stream().map(word -> word.getBytes(StandardCharsets.US_ASCII)).toList();
    private static final Logger log = LoggerFactory.getLogger(TcpTool.class);

    private final Tunnel tunnel;
    private boolean hasSent;
    private boolean refused;

    TcpTool(Tunnel tunnel) {
        this.tunnel = tunnel;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        tunnel.attachControllerIfFree(ctx.channel());
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object message) {
        ByteBuf bytes = (ByteBuf) message;
        if (!hasSent && isHttp(bytes)) {
            refused = true;
            log.warn("refused an HTTP request on the port of a tunnel");
            ctx.close();
        }
        if (refused) {
            bytes.release();
            return;
        }
        if (!hasSent) {
            hasSent = true;
            tunnel.takeControl(ctx.channel());
        }
        tunnel.received(ctx.channel(), bytes);
    }

    /** Browsers send the first line in one piece, so looking at the first bytes is enough. */
    static boolean isHttp(ByteBuf bytes) {
        for (byte[] word : HTTP) {
            if (bytes.readableBytes() >= word.length
                    && Arrays.equals(ByteBufUtil.getBytes(bytes, bytes.readerIndex(), word.length), word)) return true;
        }
        return false;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
        switch (message) {
            case BinaryWebSocketFrame frame -> ctx.write(frame.content(), promise);
            case CloseWebSocketFrame frame -> {
                frame.release();
                ctx.close(promise);
            }
            default -> ctx.write(message, promise);
        }
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        tunnel.writabilityChanged();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        tunnel.detach(ctx.channel());
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("TCP connection of a tunnel failed: {}", cause.toString());
        ctx.close();
    }
}
