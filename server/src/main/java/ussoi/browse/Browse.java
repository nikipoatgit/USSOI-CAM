package ussoi.browse;

import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.EventLog;
import ussoi.relay.Relay;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseRequest;
import ussoi.ws.CloseCode;

import java.util.HashSet;
import java.util.Set;

/** An admin who looks at files, messages, notifications and contacts of a phone. What the phone sends is not read here. */
public final class Browse extends Relay {
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);

    private final EventLog events;
    private final Set<String> seen = new HashSet<>();

    public Browse(Owner owner, EventExecutor loop, EventLog events, Runnable onEnd) {
        super(owner, loop, BUFFER, onEnd);
        this.events = events;
    }

    public String deviceId() {
        return owner.deviceId();
    }

    @Override
    protected void fromPhone(ByteBuf bytes) {
        toBrowser(bytes.retain());
    }

    @Override
    protected void fromBrowser(ByteBuf bytes) {
        BrowseMessage message;
        try {
            message = BrowseMessage.parseFrom(bytes.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            finish(CloseCode.PROTOCOL_ERROR, "A message could not be read.");
            return;
        }
        if (!message.hasRequest()) {
            log.warn("{}: a browser may not send {}, ignored", owner.deviceId(), message.getKindCase());
            return;
        }
        String kind = kind(message.getRequest());
        if (kind != null && seen.add(kind)) events.addSent("browse", kind, owner.deviceId(), owner.userId());
        toPhone(bytes.retain());
    }

    private static String kind(BrowseRequest request) {
        return switch (request.getWhatCase()) {
            case LIST_FOLDER -> "files";
            case LIST_CONVERSATIONS, LIST_MESSAGES -> "messages";
            case LIST_NOTIFICATIONS -> "notifications";
            case LIST_CONTACTS -> "contacts";
            case WHAT_NOT_SET -> null;
        };
    }
}
