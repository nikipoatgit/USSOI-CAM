package ussoi.tunnel;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TunnelTest {
    private final Tunnel tunnel = new Tunnel("test", ImmediateEventExecutor.INSTANCE);
    private final EmbeddedChannel phone = new EmbeddedChannel();
    private final EmbeddedChannel controller = new EmbeddedChannel();
    private final EmbeddedChannel listener = new EmbeddedChannel();

    private static ByteBuf bytes(int... values) {
        ByteBuf buf = Unpooled.buffer();
        for (int v : values) buf.writeByte(v);
        return buf;
    }

    private static int firstByte(EmbeddedChannel channel) {
        BinaryWebSocketFrame frame = channel.readOutbound();
        try {
            return frame.content().getByte(0);
        } finally {
            frame.release();
        }
    }

    private static void fill(EmbeddedChannel channel, boolean full) {
        channel.unsafe().outboundBuffer().setUserDefinedWritability(1, !full);
    }

    @Test
    void relaysBothWaysAndCopiesOnlyPhoneBytesToListeners() {
        tunnel.attachPhone(phone);
        tunnel.attachController(controller);
        tunnel.attachListener(listener);
        assertEquals(new Tunnel.Usage(true, 1, 1), tunnel.usage());

        ByteBuf up = bytes(1);
        tunnel.received(phone, up);
        assertEquals(1, firstByte(controller));
        assertEquals(1, firstByte(listener));
        assertEquals(0, up.refCnt());

        tunnel.received(controller, bytes(2));
        assertEquals(2, firstByte(phone));
        assertNull(listener.readOutbound());

        tunnel.received(listener, bytes(3));
        assertNull(phone.readOutbound());
    }

    @Test
    void slowSidePausesTheOther() {
        tunnel.attachPhone(phone);
        tunnel.attachController(controller);

        fill(controller, true);
        tunnel.writabilityChanged();
        assertFalse(phone.config().isAutoRead());
        tunnel.received(phone, bytes(1));  // already read before the pause
        assertEquals(1, firstByte(controller));

        fill(controller, false);
        tunnel.writabilityChanged();
        assertTrue(phone.config().isAutoRead());

        fill(controller, true);
        tunnel.writabilityChanged();
        tunnel.detach(controller);
        assertTrue(phone.config().isAutoRead());
    }

    @Test
    void slowListenerIsDisconnectedAndNothingElse() {
        tunnel.attachPhone(phone);
        tunnel.attachController(controller);
        tunnel.attachListener(listener);
        fill(listener, true);
        tunnel.received(phone, bytes(1));
        assertFalse(listener.isActive());
        assertTrue(phone.isActive());
        assertTrue(phone.config().isAutoRead());
        assertEquals(1, firstByte(controller));
    }

    @Test
    void aPausedPhoneStillGetsPongs() {
        TunnelSocket socket = new TunnelSocket(tunnel, TunnelSocket.Mode.PHONE, null);
        phone.pipeline().addLast(socket);
        phone.freezeTime();
        socket.start(phone.pipeline().context(socket));
        tunnel.attachController(controller);
        fill(controller, true);
        tunnel.writabilityChanged();
        assertFalse(phone.config().isAutoRead());
        phone.releaseOutbound();
        // OkHttp fails a socket when nothing answers a ping before the next one, 10 s later.
        phone.advanceTimeBy(9, TimeUnit.SECONDS);
        phone.runScheduledPendingTasks();
        assertInstanceOf(PongWebSocketFrame.class, phone.readOutbound());
    }

    @Test
    void endingAUserClosesOnlyTheirTools() {
        controller.attr(Tunnel.OWNER).set("former");
        listener.attr(Tunnel.OWNER).set("other");
        tunnel.attachPhone(phone);
        tunnel.attachController(controller);
        tunnel.attachListener(listener);
        tunnel.closeUser("former");
        CloseWebSocketFrame close = controller.readOutbound();
        assertEquals(4404, close.statusCode());
        close.release();
        assertNull(listener.readOutbound());
        assertNull(phone.readOutbound());
    }

    @Test
    void newerConnectionReplacesTheOld() {
        tunnel.attachPhone(phone);
        EmbeddedChannel newer = new EmbeddedChannel();
        tunnel.attachPhone(newer);
        CloseWebSocketFrame close = phone.readOutbound();
        assertEquals(4409, close.statusCode());
        close.release();
        tunnel.detach(phone);
        assertTrue(tunnel.usage().phoneConnected());
    }
}
