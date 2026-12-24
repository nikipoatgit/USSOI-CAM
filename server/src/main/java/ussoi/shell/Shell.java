package ussoi.shell;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.EventLog;
import ussoi.relay.Relay;
import ussoi.v1.ShellMessage;
import ussoi.v1.ShellSize;
import ussoi.ws.CloseCode;

import java.util.List;

/** One remote shell. The lines typed go to the command log. */
public final class Shell extends Relay {
    private static final int MAX_CELLS = 500;
    /** Small, because output that waits here delays the effect of Ctrl C. */
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(16 * 1024, 64 * 1024);

    private final EventLog events;
    private final TypedLines typed = new TypedLines();

    public Shell(Owner owner, EventExecutor loop, EventLog events, Runnable onEnd) {
        super(owner, loop, BUFFER, onEnd);
        this.events = events;
    }

    @Override
    protected void fromPhone(ByteBuf bytes) {
        ShellMessage message = parse(bytes);
        if (message != null && (message.hasData() || message.hasExit())) toBrowser(bytes.retain());
    }

    @Override
    protected void fromBrowser(ByteBuf bytes) {
        ShellMessage message = parse(bytes);
        if (message == null) return;
        switch (message.getKindCase()) {
            case DATA -> {
                record(message.getData());
                toPhone(bytes(message));
            }
            case SIZE -> toPhone(bytes(ShellMessage.newBuilder().setSize(ShellSize.newBuilder()
                    .setColumns(Math.clamp(message.getSize().getColumns(), 1, MAX_CELLS))
                    .setRows(Math.clamp(message.getSize().getRows(), 1, MAX_CELLS))).build()));
            default -> { }
        }
    }

    /** One entry for each message, so that pasted text does not fill the log with its lines. */
    private void record(ByteString data) {
        List<String> lines = typed.feed(data.toByteArray());
        if (!lines.isEmpty()) events.addSent("shell", String.join("; ", lines), owner.deviceId(), owner.userId());
    }

    /** Null if it is not readable, and then the shell has ended. */
    private ShellMessage parse(ByteBuf bytes) {
        try {
            return ShellMessage.parseFrom(bytes.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            finish(CloseCode.PROTOCOL_ERROR, "A message could not be read.");
            return null;
        }
    }

    private static ByteBuf bytes(ShellMessage message) {
        return Unpooled.wrappedBuffer(message.toByteArray());
    }
}
