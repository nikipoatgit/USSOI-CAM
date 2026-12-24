package ussoi.relay;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.concurrent.TimeUnit;

/**
 * A socket of a phone joined to one of the admin who asked for it. It is used once and ends when either side leaves, or
 * if they are not both there within the time of {@link #JOIN_LIMIT_S}.
 *
 * <p>{@link RelayRegistry} creates it before the phone is asked. State belongs to one event loop. A side that cannot
 * keep up stops the reading of the other.
 */
public abstract class Relay implements RelaySocket.Target {
    /**
     * What a relay belongs to.
     *
     * @param id random id that both sides name when they open their socket
     * @param deviceId the phone
     * @param userId the admin
     * @param loginHash hash of the login that opened it. No other one may use it
     */
    public record Owner(String id, String deviceId, String userId, String loginHash) {}

    /** Time for both sides to open their socket. */
    private static final int JOIN_LIMIT_S = 20;

    protected final Logger log = LoggerFactory.getLogger(getClass());
    protected final Owner owner;
    private final EventExecutor loop;
    private final WriteBufferWaterMark buffer;
    private final Runnable onEnd;
    private Channel phone;
    private Channel browser;
    /** True once the relay has ended. It cannot be used again. */
    private boolean over;

    /**
     * Starts the time limit for both sides to come.
     *
     * @param loop the event loop that all state belongs to
     * @param buffer how much may wait for a slow side before the other is no longer read
     * @param onEnd runs once on the event loop when the relay ends
     */
    protected Relay(Owner owner, EventExecutor loop, WriteBufferWaterMark buffer, Runnable onEnd) {
        this.owner = owner;
        this.loop = loop;
        this.buffer = buffer;
        this.onEnd = onEnd;
        loop.schedule(() -> {
            if (phone == null || browser == null) finish(CloseCode.NORMAL, "It was not opened in time.");
        }, JOIN_LIMIT_S, TimeUnit.SECONDS);
    }

    /**
     * Handles one message of the phone. Called on the event loop of the relay.
     *
     * @param bytes released after the call. Retain them to pass them on
     */
    protected abstract void fromPhone(ByteBuf bytes);

    /**
     * Handles one message of the browser. Called on the event loop of the relay.
     *
     * @param bytes released after the call. Retain them to pass them on
     */
    protected abstract void fromBrowser(ByteBuf bytes);

    /** Joins one side. A second socket for the same side is closed, and so is any after the end. */
    @Override
    public final void attach(Channel channel, boolean isPhone) {
        channel.config().setWriteBufferWaterMark(buffer);
        loop.execute(() -> {
            if (over || (isPhone ? phone : browser) != null) {
                SocketHandler.close(channel, CloseCode.UNKNOWN_TARGET, "This has ended.");
                return;
            }
            if (isPhone) phone = channel;
            else browser = channel;
            if (phone != null && browser != null) log.info("{}: opened by {}", owner.deviceId, owner.userId);
            applyBackpressure();
        });
    }

    @Override
    public final void detach(Channel channel) {
        loop.execute(() -> {
            if (channel == phone) finish(CloseCode.NORMAL, "The connection to the phone was lost.");
            else if (channel == browser) finish(CloseCode.NORMAL, "The browser left.");
        });
    }

    @Override
    public final void received(Channel from, ByteBuf payload) {
        ByteBuf bytes = payload.retain();
        loop.execute(() -> {
            try {
                if (over) return;
                if (from == phone) fromPhone(bytes);
                else if (from == browser) fromBrowser(bytes);
                applyBackpressure();
            } finally {
                bytes.release();
            }
        });
    }

    @Override
    public final void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    /** Ends the relay with a close code for both sides. May be called from any thread. */
    final void end(int code, String reason) {
        loop.execute(() -> finish(code, reason));
    }

    /**
     * Ends the relay and closes both sides. Only the first call counts. Call it on the event loop.
     *
     * @param code one of {@link CloseCode}
     * @param reason text for people, sent to both sides and logged
     */
    protected final void finish(int code, String reason) {
        if (over) return;
        over = true;
        log.info("{}: ended for {}: {}", owner.deviceId, owner.userId, reason);
        close(phone, code, reason);
        close(browser, code, reason);
        onEnd.run();
    }

    private static void close(Channel channel, int code, String reason) {
        if (channel == null) return;
        channel.config().setAutoRead(true);  // to see the answer to the close
        SocketHandler.close(channel, code, reason);
    }

    /** Sends to the phone, on the event loop. Takes over one reference to the bytes. */
    protected final void toPhone(ByteBuf bytes) {
        send(phone, bytes);
    }

    /** Sends to the browser, on the event loop. Takes over one reference to the bytes. */
    protected final void toBrowser(ByteBuf bytes) {
        send(browser, bytes);
    }

    private static void send(Channel to, ByteBuf bytes) {
        if (to == null) bytes.release();
        else to.writeAndFlush(new BinaryWebSocketFrame(bytes));
    }

    /** Reads each side only while the other is there and can take more. */
    private void applyBackpressure() {
        if (over) return;
        if (phone != null) phone.config().setAutoRead(browser != null && browser.isWritable());
        if (browser != null) browser.config().setAutoRead(phone != null && phone.isWritable());
    }
}
