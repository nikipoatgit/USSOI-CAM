package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The UDP port of a tunnel. The program that sends first controls, and the bytes of the phone go back to its address.
 * UDP has no connection, so the program counts as gone when it has sent nothing for a while.
 */
final class UdpTool extends SimpleChannelInboundHandler<DatagramPacket> implements Tunnel.DatagramTool {
    /** Another address may take over after this silence, for example the same program after a restart. */
    private static final long TAKE_OVER_NS = TimeUnit.SECONDS.toNanos(5);
    /** After this silence nothing is sent to the program any more. */
    private static final long GONE_NS = TimeUnit.SECONDS.toNanos(60);
    private static final int CHECK_S = 10;
    /** Fits in one packet on usual networks. */
    private static final int MAX_DATAGRAM = 1400;
    private static final Logger log = LoggerFactory.getLogger(UdpTool.class);

    private final Tunnel tunnel;
    private volatile Channel channel;
    /** Where the bytes go, or null. Written on the event loop of the port, read on that of the tunnel. */
    private volatile InetSocketAddress program;
    private long heardAt;
    private Future<?> check;

    UdpTool(Tunnel tunnel) {
        this.tunnel = tunnel;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        channel = ctx.channel();
        check = ctx.executor().scheduleWithFixedDelay(this::forgetSilent, CHECK_S, CHECK_S, TimeUnit.SECONDS);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket packet) {
        long now = System.nanoTime();
        if (program != null && !program.equals(packet.sender()) && now - heardAt < TAKE_OVER_NS) return;
        program = packet.sender();
        heardAt = now;
        tunnel.received(this, packet.content().retain());
    }

    private void forgetSilent() {
        if (program == null || System.nanoTime() - heardAt < GONE_NS) return;
        program = null;
        tunnel.detach(this);
    }

    @Override
    public void send(ByteBuf bytes) {
        InetSocketAddress to = program;
        if (to == null) return;
        for (int at = bytes.readerIndex(); at < bytes.writerIndex(); at += MAX_DATAGRAM) {
            if (!channel.isWritable()) return;  // like any UDP that is too fast
            int length = Math.min(MAX_DATAGRAM, bytes.writerIndex() - at);
            channel.write(new DatagramPacket(bytes.retainedSlice(at, length), to));
        }
        channel.flush();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        check.cancel(false);
        program = null;
        tunnel.detach(this);
    }

    /** The port stays open: such an error is about one packet, for example to a program that has ended. */
    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("UDP port of a tunnel: {}", cause.toString());
    }
}
