package ussoi.http;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * Closes a connection whose request does not arrive completely in time. A client that sends one byte now and then never
 * looks idle, but its unfinished request takes memory. It stands before the HTTP decoder and is removed for a
 * WebSocket. There is one for each connection, used only on its event loop.
 */
public final class RequestDeadline extends ChannelInboundHandlerAdapter {
    /** The time for a whole request, counted from its first bytes. */
    public static final long LIMIT_MS = 15_000;
    private static final Logger log = LoggerFactory.getLogger(RequestDeadline.class);

    private final long limitMs;
    /** Null while no request is on its way. */
    private Future<?> deadline;

    public RequestDeadline(long limitMs) {
        this.limitMs = limitMs;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object bytes) {
        if (deadline == null) {
            deadline = ctx.executor().schedule(() -> {
                log.debug("closing a connection whose request took too long");
                ctx.close();
            }, limitMs, TimeUnit.MILLISECONDS);
        }
        ctx.fireChannelRead(bytes);
    }

    /** Stops the clock. {@link HttpHandler} calls it for each complete request. */
    void requestComplete() {
        if (deadline != null) deadline.cancel(false);
        deadline = null;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        requestComplete();
        ctx.fireChannelInactive();
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        requestComplete();
    }
}
