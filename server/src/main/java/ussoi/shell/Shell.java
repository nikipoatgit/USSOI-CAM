package ussoi.shell;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.db.EventLog;
import ussoi.v1.ShellMessage;
import ussoi.v1.ShellSize;
import ussoi.ws.CloseCode;
import ussoi.ws.SocketHandler;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * One remote shell: a socket of the phone and one of the admin who opened it. It is used once and ends when either
 * side leaves. State belongs to one event loop. A side that cannot keep up stops the reading of the other.
 */
public final class Shell {
    private static final int JOIN_LIMIT_S = 20;
    private static final int MAX_CELLS = 500;
    /** Small, because output that waits here delays the effect of Ctrl C. */
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(16 * 1024, 64 * 1024);
    private static final Logger log = LoggerFactory.getLogger(Shell.class);

    final String id;
    final String deviceId;
    final String userId;
    /** The login that opened it. No other one may use it. */
    final String loginHash;
    private final EventExecutor loop;
    private final EventLog events;
    private final Runnable onEnd;
    private final TypedLines typed = new TypedLines();
    private Channel phone;
    private Channel browser;
    private boolean over;

    Shell(String id, String deviceId, String userId, String loginHash, EventExecutor loop, EventLog events, Runnable onEnd) {
        this.id = id;
        this.deviceId = deviceId;
        this.userId = userId;
        this.loginHash = loginHash;
        this.loop = loop;
        this.events = events;
        this.onEnd = onEnd;
        loop.schedule(() -> {
            if (phone == null || browser == null) finish(CloseCode.NORMAL, "The shell was not opened in time.");
        }, JOIN_LIMIT_S, TimeUnit.SECONDS);
    }

    void attach(Channel channel, boolean isPhone) {
        channel.config().setWriteBufferWaterMark(BUFFER);
        loop.execute(() -> {
            if (over || (isPhone ? phone : browser) != null) {
                SocketHandler.close(channel, CloseCode.UNKNOWN_TARGET, "This shell has ended.");
                return;
            }
            if (isPhone) phone = channel;
            else browser = channel;
            if (phone != null && browser != null) log.info("{}: shell of {} opened", deviceId, userId);
            applyBackpressure();
        });
    }

    void detach(Channel channel) {
        loop.execute(() -> {
            if (channel == phone) finish(CloseCode.NORMAL, "The connection to the phone was lost.");
            else if (channel == browser) finish(CloseCode.NORMAL, "The browser left.");
        });
    }

    void received(Channel from, byte[] bytes) {
        loop.execute(() -> {
            if (over) return;
            ShellMessage message;
            try {
                message = ShellMessage.parseFrom(bytes);
            } catch (InvalidProtocolBufferException e) {
                finish(CloseCode.PROTOCOL_ERROR, "A message could not be read.");
                return;
            }
            if (from == browser) fromBrowser(message);
            else if (from == phone && (message.hasData() || message.hasExit())) send(browser, message);
            applyBackpressure();
        });
    }

    private void fromBrowser(ShellMessage message) {
        switch (message.getKindCase()) {
            case DATA -> {
                record(message.getData());
                send(phone, message);
            }
            case SIZE -> send(phone, ShellMessage.newBuilder().setSize(ShellSize.newBuilder()
                    .setColumns(Math.clamp(message.getSize().getColumns(), 1, MAX_CELLS))
                    .setRows(Math.clamp(message.getSize().getRows(), 1, MAX_CELLS))).build());
            default -> { }
        }
    }

    /** One entry for each message, so that pasted text does not fill the log with its lines. */
    private void record(ByteString data) {
        List<String> lines = typed.feed(data.toByteArray());
        if (!lines.isEmpty()) events.addShellInput(String.join("; ", lines), deviceId, userId);
    }

    void writabilityChanged() {
        loop.execute(this::applyBackpressure);
    }

    /** May be called from any thread. */
    void end(int code, String reason) {
        loop.execute(() -> finish(code, reason));
    }

    private void finish(int code, String reason) {
        if (over) return;
        over = true;
        log.info("{}: shell of {} ended: {}", deviceId, userId, reason);
        close(phone, code, reason);
        close(browser, code, reason);
        onEnd.run();
    }

    private static void close(Channel channel, int code, String reason) {
        if (channel == null) return;
        channel.config().setAutoRead(true);  // to see the answer to the close
        SocketHandler.close(channel, code, reason);
    }

    private static void send(Channel to, ShellMessage message) {
        if (to != null) to.writeAndFlush(new BinaryWebSocketFrame(Unpooled.wrappedBuffer(message.toByteArray())));
    }

    private void applyBackpressure() {
        if (over) return;
        if (phone != null) phone.config().setAutoRead(browser != null && browser.isWritable());
        if (browser != null) browser.config().setAutoRead(phone != null && phone.isWritable());
    }
}
