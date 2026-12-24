package ussoi.browse;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.buffer.ByteBuf;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.util.concurrent.EventExecutor;
import ussoi.db.SavedDataStore;
import ussoi.relay.Relay;
import ussoi.v1.BrowseMessage;
import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;
import ussoi.ws.CloseCode;

import java.util.HashMap;
import java.util.Map;

/**
 * An admin who looks at files, messages, notifications and contacts of a phone. Requests go to the phone, its answers
 * go to the browser. What the phone answers is saved on the way in {@link SavedDataStore}.
 * {@link ussoi.relay.RelayRegistry} creates it for {@link ussoi.api.BrowseApi}.
 */
public final class BrowseSession extends Relay {
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);
    /** Most lists that are collected at a time. The phone allows 16 waiting requests. */
    private static final int MAX_WAITING = 64;
    /** Largest list that is saved. A longer one is shown, but not saved. */
    private static final int MAX_LIST_BYTES = 8 * 1024 * 1024;

    /**
     * A list on its way, which may come in several responses. Their encoded messages are put one after the other: in
     * protobuf, concatenated messages are one message with all entries.
     */
    private static final class Arriving {
        /** Kind of list, one of the constants of {@link SavedDataStore}. */
        final String kind;
        /** Path of a folder, empty for the other kinds. */
        final String key;
        ByteString data = ByteString.EMPTY;

        Arriving(String kind, String key) {
            this.kind = kind;
            this.key = key;
        }
    }

    private final BrowseGrantRegistry grants;
    private final SavedDataStore saved;
    /** The lists on their way, by request id. */
    private final Map<Integer, Arriving> lists = new HashMap<>();

    /**
     * Creates the relay for one opening. The id of the owner is also that of the grant.
     *
     * @param grants logs what is looked at
     * @param saved where the answers go
     */
    public BrowseSession(Owner owner, EventExecutor loop, BrowseGrantRegistry grants, SavedDataStore saved,
                         Runnable onEnd) {
        super(owner, loop, BUFFER, onEnd);
        this.grants = grants;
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
        else if (message.hasResponse()) save(message.getResponse());
        toBrowser(bytes.retain());
    }

    /** Saves an answer. Messages and notifications are saved one by one, lists only as a whole. */
    private void save(BrowseResponse response) {
        switch (response.getResultCase()) {
            case MESSAGES -> saved.saveMessages(owner.deviceId(), response.getMessages().getMessagesList());
            case NOTIFICATIONS -> saved.saveNotifications(owner.deviceId(), response.getNotifications(),
                    response.getIsLast());
            default -> saveList(response);
        }
    }

    /**
     * Collects the parts of a list and saves it with the last one. If the phone says it is unchanged, only the time of
     * the saved list is renewed.
     */
    private void saveList(BrowseResponse response) {
        Arriving list = lists.get(response.getId());
        if (list == null) return;
        if (response.getUnchanged()) {
            saved.confirmList(owner.deviceId(), list.kind, list.key);
        } else {
            list.data = list.data.concat(switch (response.getResultCase()) {
                case FOLDER -> response.getFolder().toByteString();
                case CONVERSATIONS -> response.getConversations().toByteString();
                case CONTACTS -> response.getContacts().toByteString();
                default -> ByteString.EMPTY;
            });
            if (list.data.size() > MAX_LIST_BYTES) lists.remove(response.getId());
            // Without a fingerprint the phone did not finish it.
            else if (response.getIsLast() && !response.getFingerprint().isEmpty()) {
                saved.saveList(owner.deviceId(), list.kind, list.key, list.data.toByteArray(),
                        response.getFingerprint().toByteArray());
            }
        }
        if (response.getIsLast()) lists.remove(response.getId());
    }

    @Override
    protected void fromBrowser(ByteBuf bytes) {
        BrowseMessage message = parse(bytes);
        if (message == null) return;
        if (!message.hasRequest()) {
            log.warn("{}: a browser may not send {}, ignored", owner.deviceId(), message.getPayloadCase());
            return;
        }
        BrowseRequest request = message.getRequest();
        String kind = kind(request);
        if (kind != null) grants.logAccess(owner.id(), kind);
        Arriving list = switch (request.getQueryCase()) {
            case LIST_FOLDER -> new Arriving(SavedDataStore.FOLDER, request.getListFolder().getPath());
            case LIST_CONVERSATIONS -> new Arriving(SavedDataStore.CONVERSATIONS, "");
            case LIST_CONTACTS -> new Arriving(SavedDataStore.CONTACTS, "");
            default -> null;
        };
        if (list != null && lists.size() < MAX_WAITING) lists.put(request.getId(), list);
        toPhone(bytes.retain());
    }

    /**
     * Reads a message.
     *
     * @return {@code null} if it cannot be read, which ends the relay
     */
    private BrowseMessage parse(ByteBuf bytes) {
        try {
            return BrowseMessage.parseFrom(bytes.nioBuffer());
        } catch (InvalidProtocolBufferException e) {
            finish(CloseCode.PROTOCOL_ERROR, "A message could not be read.");
            return null;
        }
    }

    /** The word for the command log, or {@code null} for a request that is not known. */
    private static String kind(BrowseRequest request) {
        return switch (request.getQueryCase()) {
            case LIST_FOLDER -> "files";
            case LIST_CONVERSATIONS, SYNC_MESSAGES -> "messages";
            case LIST_NOTIFICATIONS -> "notifications";
            case LIST_CONTACTS -> "contacts";
            case QUERY_NOT_SET -> null;
        };
    }
}
