package ussoi.browse;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.PhoneData;
import ussoi.relay.Relay;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseReply;
import ussoi.v1.BrowseRequest;
import ussoi.ws.CloseCode;

import java.util.HashMap;
import java.util.Map;

/** An admin who looks at files, messages, notifications and contacts of a phone. What the phone answers is saved. */
public final class Browse extends Relay {
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);
    /** The phone allows 16. */
    private static final int MAX_WAITING = 64;
    /** A longer list is shown, but not saved. */
    private static final int MAX_LIST_BYTES = 8 * 1024 * 1024;

    /** A list on its way. Concatenated messages are one message with all entries. */
    private static final class Arriving {
        final String kind;
        final String key;
        ByteString data = ByteString.EMPTY;

        Arriving(String kind, String key) {
            this.kind = kind;
            this.key = key;
        }
    }

    private final Visits visits;
    private final PhoneData saved;
    /** By request id. */
    private final Map<Integer, Arriving> lists = new HashMap<>();

    public Browse(Owner owner, EventExecutor loop, Visits visits, PhoneData saved, Runnable onEnd) {
        super(owner, loop, BUFFER, onEnd);
        this.visits = visits;
        this.saved = saved;
    }

    public String deviceId() {
        return owner.deviceId();
    }

    @Override
    protected void fromPhone(ByteBuf bytes) {
        BrowseMessage message = parse(bytes);
        if (message == null) return;
        // First, so that the browser finds it saved when it has seen the answer.
        if (message.hasNotification()) saved.saveNotification(owner.deviceId(), message.getNotification());
        else if (message.hasReply()) save(message.getReply());
        toBrowser(bytes.retain());
    }

    private void save(BrowseReply reply) {
        switch (reply.getWhatCase()) {
            case MESSAGES -> saved.saveMessages(owner.deviceId(), reply.getMessages().getMessagesList());
            case NOTIFICATIONS -> saved.saveNotifications(owner.deviceId(), reply.getNotifications(), reply.getLast());
            default -> saveList(reply);
        }
    }

    private void saveList(BrowseReply reply) {
        Arriving list = lists.get(reply.getId());
        if (list == null) return;
        if (reply.getUnchanged()) {
            saved.confirmList(owner.deviceId(), list.kind, list.key);
        } else {
            list.data = list.data.concat(switch (reply.getWhatCase()) {
                case FOLDER -> reply.getFolder().toByteString();
                case CONVERSATIONS -> reply.getConversations().toByteString();
                case CONTACTS -> reply.getContacts().toByteString();
                default -> ByteString.EMPTY;
            });
            if (list.data.size() > MAX_LIST_BYTES) lists.remove(reply.getId());
            // Without a fingerprint the phone did not finish it.
            else if (reply.getLast() && !reply.getFingerprint().isEmpty()) {
                saved.saveList(owner.deviceId(), list.kind, list.key, list.data.toByteArray(), reply.getFingerprint().toByteArray());
            }
        }
        if (reply.getLast()) lists.remove(reply.getId());
    }

    @Override
    protected void fromBrowser(ByteBuf bytes) {
        BrowseMessage message = parse(bytes);
        if (message == null) return;
        if (!message.hasRequest()) {
            log.warn("{}: a browser may not send {}, ignored", owner.deviceId(), message.getKindCase());
            return;
        }
        BrowseRequest request = message.getRequest();
        String kind = kind(request);
        if (kind != null) visits.looks(owner.id(), kind);
        Arriving list = switch (request.getWhatCase()) {
            case LIST_FOLDER -> new Arriving(PhoneData.FOLDER, request.getListFolder().getPath());
            case LIST_CONVERSATIONS -> new Arriving(PhoneData.CONVERSATIONS, "");
            case LIST_CONTACTS -> new Arriving(PhoneData.CONTACTS, "");
            default -> null;
        };
        if (list != null && lists.size() < MAX_WAITING) lists.put(request.getId(), list);
        toPhone(bytes.retain());
    }

    /** Null if it cannot be read, which ends the relay. */
    private BrowseMessage parse(ByteBuf bytes) {
        try {
            return BrowseMessage.parseFrom(bytes.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            finish(CloseCode.PROTOCOL_ERROR, "A message could not be read.");
            return null;
        }
    }

    private static String kind(BrowseRequest request) {
        return switch (request.getWhatCase()) {
            case LIST_FOLDER -> "files";
            case LIST_CONVERSATIONS, SYNC_MESSAGES -> "messages";
            case LIST_NOTIFICATIONS -> "notifications";
            case LIST_CONTACTS -> "contacts";
            case WHAT_NOT_SET -> null;
        };
    }
}
