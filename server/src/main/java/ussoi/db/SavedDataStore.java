package ussoi.db;

import com.google.protobuf.InvalidProtocolBufferException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.v1.Call;
import ussoi.v1.Conversation;
import ussoi.v1.ConversationList;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;
import ussoi.v1.TextMessage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * What admins have seen of the phones: lists as they were last, and every message, call and notification, also those
 * that are no longer on the phone. It stays until an admin deletes it or the phone is removed. A save counts before any call
 * that is made after it, because the database does one thing after the other.
 */
public final class SavedDataStore {
    /** The content of one folder, a {@code FolderListing}. This and the next two are the kinds of a saved list. */
    public static final String FOLDER = "folder";
    /** All contacts, a {@code ContactList}. */
    public static final String CONTACTS = "contacts";
    /** All conversations without their messages, a {@code ConversationList}. */
    public static final String CONVERSATIONS = "conversations";
    private static final String MESSAGE = "message";
    private static final String CALL = "call";
    private static final String NOTIFICATION = "notification";
    /** Of one phone. The ones not opened for longest go first. */
    private static final int MAX_FOLDERS = 2_000;
    private static final Logger log = LoggerFactory.getLogger(SavedDataStore.class);

    /**
     * A list as it was last seen. data is the protobuf message of the list, fingerprint the one that the phone made,
     * and savedAt the time in ms since 1970 when the phone last sent or confirmed it.
     */
    public record SavedList(byte[] data, byte[] fingerprint, long savedAt) {}

    /** A position in a list by time. Entries with the same time are in the order of their ids. */
    public record Cursor(long timestamp, long id) {
        /** Starts a list at its newest entry. */
        public static final Cursor NEWEST = new Cursor(Long.MAX_VALUE, Long.MAX_VALUE);
    }

    private final Database db;

    public SavedDataStore(Database db) {
        this.db = db;
    }

    /**
     * Saves a list in place of the one before. Conversations that are no longer on the phone stay in the saved list.
     *
     * @param kind {@link #FOLDER}, {@link #CONTACTS} or {@link #CONVERSATIONS}
     * @param key the path of a folder, else empty
     */
    public void saveList(String deviceId, String kind, String key, byte[] data, byte[] fingerprint) {
        save(c -> {
            byte[] kept = kind.equals(CONVERSATIONS) ? withDeleted(c, deviceId, data) : data;
            Sql.update(c, "INSERT OR REPLACE INTO saved_lists(device_id,kind,key,data,fingerprint,saved_at)"
                    + " SELECT device_id,?,?,?,?,? FROM devices WHERE device_id=?",
                    kind, key, kept, fingerprint, System.currentTimeMillis(), deviceId);
            if (kind.equals(FOLDER) && Sql.one(c, rs -> rs.getInt(1), "SELECT count(*) FROM saved_lists WHERE device_id=? AND kind=?",
                    deviceId, kind).orElseThrow() > MAX_FOLDERS) {
                Sql.update(c, "DELETE FROM saved_lists WHERE device_id=? AND kind=? AND key IN (SELECT key FROM saved_lists"
                        + " WHERE device_id=? AND kind=? ORDER BY saved_at DESC LIMIT -1 OFFSET ?)",
                        deviceId, kind, deviceId, kind, MAX_FOLDERS);
            }
        });
    }

    /** Gives a saved list a new time, because the phone says that it is still right. */
    public void confirmList(String deviceId, String kind, String key) {
        save(c -> Sql.update(c, "UPDATE saved_lists SET saved_at=? WHERE device_id=? AND kind=? AND key=?",
                System.currentTimeMillis(), deviceId, kind, key));
    }

    /** Saves messages. One that is there already is replaced if it has changed. */
    public void saveMessages(String deviceId, List<TextMessage> messages) {
        save(c -> {
            for (TextMessage m : messages) {
                put(c, deviceId, MESSAGE, m.getId(), m.getTimestampMs(), m.getConversationId(), false, m.toByteArray());
            }
        });
    }

    /** Saves calls. One that is there already is replaced if it has changed. */
    public void saveCalls(String deviceId, List<Call> calls) {
        save(c -> {
            for (Call call : calls) put(c, deviceId, CALL, call.getId(), call.getTimestampMs(), 0, false, call.toByteArray());
        });
    }

    /** Saves one notification, with whether it is still on the phone. */
    public void saveNotification(String deviceId, Notification notification) {
        save(c -> put(c, deviceId, notification));
    }

    /**
     * Saves a part of the notifications that the phone sends.
     *
     * @param isLast true for the last part: then all others than the active ones have been dismissed
     */
    public void saveNotifications(String deviceId, NotificationList list, boolean isLast) {
        save(c -> {
            for (Notification notification : list.getNotificationsList()) put(c, deviceId, notification);
            if (!isLast) return;
            Set<Long> active = new HashSet<>(list.getActiveIdsList());
            for (long id : Sql.list(c, rs -> rs.getLong(1),
                    "SELECT id FROM saved_items WHERE device_nr=" + Sql.DEVICE_NR + " AND kind=? AND showing=1", deviceId, NOTIFICATION)) {
                if (active.contains(id)) continue;
                Sql.update(c, "UPDATE saved_items SET showing=0 WHERE device_nr=" + Sql.DEVICE_NR + " AND kind=? AND id=? AND showing=1",
                        deviceId, NOTIFICATION, id);
            }
        });
    }

    /**
     * Gives a saved list, empty if it was never seen.
     *
     * @param key the path of a folder, else empty
     */
    public CompletableFuture<Optional<SavedList>> list(String deviceId, String kind, String key) {
        return db.call(c -> Sql.one(c, rs -> new SavedList(rs.getBytes(1), rs.getBytes(2), rs.getLong(3)),
                "SELECT data,fingerprint,saved_at FROM saved_lists WHERE device_id=? AND kind=? AND key=?", deviceId, kind, key));
    }

    /**
     * Gives messages of a conversation, newest first.
     *
     * @param before only older ones than this, {@link Cursor#NEWEST} for the first part
     */
    public CompletableFuture<List<TextMessage>> messages(String deviceId, long conversationId, Cursor before,
            int limit) {
        return db.call(c -> items(c, deviceId, MESSAGE, conversationId, before, limit,
                (data, active) -> TextMessage.parseFrom(data)));
    }

    /**
     * Gives calls, newest first.
     *
     * @param before only older ones than this, {@link Cursor#NEWEST} for the first part
     */
    public CompletableFuture<List<Call>> calls(String deviceId, Cursor before, int limit) {
        return db.call(c -> items(c, deviceId, CALL, 0, before, limit, (data, active) -> Call.parseFrom(data)));
    }

    /**
     * Gives notifications, newest first.
     *
     * @param before only older ones than this, {@link Cursor#NEWEST} for the first part
     */
    public CompletableFuture<List<Notification>> notifications(String deviceId, Cursor before, int limit) {
        return db.call(c -> items(c, deviceId, NOTIFICATION, 0, before, limit,
                (data, active) -> Notification.parseFrom(data).toBuilder().setIsActive(active).build()));
    }

    /** Gives the message with the highest id, from which the phone goes on. */
    public CompletableFuture<Optional<Cursor>> lastMessage(String deviceId) {
        return last(deviceId, MESSAGE);
    }

    /** Gives the call with the highest id, from which the phone goes on. */
    public CompletableFuture<Optional<Cursor>> lastCall(String deviceId) {
        return last(deviceId, CALL);
    }

    /** Gives the notification with the highest id, from which the phone goes on. */
    public CompletableFuture<Optional<Cursor>> lastNotification(String deviceId) {
        return last(deviceId, NOTIFICATION);
    }

    /**
     * Deletes all that is saved of a phone, also from the write-ahead log. End the browsing first, else what is on its
     * way is saved again.
     */
    public CompletableFuture<Void> deleteSavedData(String deviceId) {
        return db.callAtomic(c -> {
            Sql.update(c, "DELETE FROM saved_lists WHERE device_id=?", deviceId);
            Sql.update(c, "DELETE FROM saved_items WHERE device_nr=" + Sql.DEVICE_NR, deviceId);
            return null;
        }).thenCompose(done -> db.call(c -> {
            Database.forgetDeleted(c);
            return null;
        }));
    }

    private interface Change {
        void run(Connection c) throws SQLException;
    }

    /** Turns a stored entry back into its message. */
    private interface Reader<T> {
        T read(byte[] data, boolean active) throws InvalidProtocolBufferException;
    }

    /** Runs a change in one transaction. A failure is only logged, because nobody waits for it. */
    private void save(Change change) {
        db.callAtomic(c -> {
            change.run(c);
            return null;
        }).whenComplete((done, e) -> {
            if (e != null) log.warn("cannot save the data of a phone: {}", e.getMessage());
        });
    }

    private static void put(Connection c, String deviceId, Notification n) throws SQLException {
        put(c, deviceId, NOTIFICATION, n.getId(), n.getTimestampMs(), 0, n.getIsActive(), n.toByteArray());
    }

    private static void put(Connection c, String deviceId, String kind, long id, long timestamp, long groupId,
                            boolean active, byte[] data) throws SQLException {
        // The SELECT makes what arrives while its phone is being removed go nowhere. What is there already is not written again.
        Sql.update(c, "INSERT INTO saved_items(device_nr,kind,id,at,group_id,showing,data)"
                + " SELECT nr,?,?,?,?,?,? FROM device_numbers WHERE device_id=?"
                + " ON CONFLICT DO UPDATE SET group_id=excluded.group_id,showing=excluded.showing,data=excluded.data"
                + " WHERE (group_id,showing,data)<>(excluded.group_id,excluded.showing,excluded.data)",
                kind, id, timestamp, groupId, active ? 1 : 0, data, deviceId);
    }

    private static <T> List<T> items(Connection c, String deviceId, String kind, long groupId, Cursor before, int limit,
                                     Reader<T> reader) throws SQLException {
        return Sql.list(c, rs -> {
            try {
                return reader.read(rs.getBytes(1), rs.getInt(2) == 1);
            } catch (InvalidProtocolBufferException e) {
                throw new SQLException("a saved entry is damaged", e);
            }
        }, "SELECT data,showing FROM saved_items WHERE device_nr=" + Sql.DEVICE_NR + " AND kind=? AND group_id=? AND (at,id)<(?,?)"
                + " ORDER BY at DESC,id DESC LIMIT ?", deviceId, kind, groupId, before.timestamp(), before.id(), limit);
    }

    private CompletableFuture<Optional<Cursor>> last(String deviceId, String kind) {
        return db.call(c -> Sql.one(c, rs -> new Cursor(rs.getLong(2), rs.getLong(1)),
                "SELECT id,at FROM saved_items WHERE device_nr=" + Sql.DEVICE_NR + " AND kind=? ORDER BY id DESC,at DESC LIMIT 1",
                deviceId, kind));
    }

    /**
     * Adds the saved conversations that the phone does not have any more.
     *
     * @param fresh the {@code ConversationList} from the phone, whose entries win over the saved ones
     * @return the joined list, newest first
     */
    private static byte[] withDeleted(Connection c, String deviceId, byte[] fresh) throws SQLException {
        Optional<byte[]> old = Sql.one(c, rs -> rs.getBytes(1),
                "SELECT data FROM saved_lists WHERE device_id=? AND kind=? AND key=''", deviceId, CONVERSATIONS);
        if (old.isEmpty()) return fresh;
        try {
            Map<Long, Conversation> all = new LinkedHashMap<>();
            for (Conversation known : ConversationList.parseFrom(old.get()).getConversationsList()) all.put(known.getId(), known);
            for (Conversation now : ConversationList.parseFrom(fresh).getConversationsList()) all.put(now.getId(), now);
            List<Conversation> sorted = new ArrayList<>(all.values());
            sorted.sort(Comparator.comparingLong(Conversation::getTimestampMs).reversed());
            return ConversationList.newBuilder().addAllConversations(sorted).build().toByteArray();
        } catch (InvalidProtocolBufferException e) {
            throw new SQLException("a saved list is damaged", e);
        }
    }
}
