package com.github.nikipo.ussoi.browse;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;

import com.google.protobuf.ByteString;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import ussoi.v1.BrowseResponse;
import ussoi.v1.Conversation;
import ussoi.v1.ConversationList;
import ussoi.v1.ErrorCode;
import ussoi.v1.MessageList;
import ussoi.v1.Participant;
import ussoi.v1.SyncMessages;
import ussoi.v1.TextMessage;

/**
 * SMS, as Android's own store has them. Belongs to one session and its thread.
 * Some of the providers it reads are not documented by Android. A phone that refuses them gets a plain error.
 */
final class MessageReader {

    /** Messages in one answer to a sync request. */
    private static final int PAGE = 500;
    /** Longer texts are cut, so that one message always fits into a response. */
    private static final int MAX_CHARS = 20_000;
    /** Not in Android's public list, but on every phone. "simple" gives one row for each conversation. */
    private static final Uri THREADS = Uri.parse("content://mms-sms/conversations?simple=true");
    /** The numbers that {@code recipient_ids} of a conversation point to. Not in the public list either. */
    private static final Uri ADDRESSES = Uri.parse("content://mms-sms/canonical-addresses");

    private final ContentResolver resolver;
    private final ContactReader contacts;

    MessageReader(Context context, ContactReader contacts) {
        resolver = context.getContentResolver();
        this.contacts = contacts;
    }

    /**
     * Sends all conversations that have messages, the latest first.
     *
     * @param knownFingerprint fingerprint of the list the server has, empty for none
     * @throws BrowseException if the phone does not give out its messages
     */
    void conversations(ByteString knownFingerprint, BrowseSource.Sink sink) throws IOException, InterruptedException {
        ChunkedListSender<Conversation> sender = new ChunkedListSender<>(sink, knownFingerprint,
                entries -> BrowseResponse.newBuilder()
                .setConversations(ConversationList.newBuilder().addAllConversations(entries)));
        Map<String, String> numbers = new HashMap<>();
        try (Cursor rows = query(ADDRESSES, null, null, null, null)) {
            int id = rows.getColumnIndexOrThrow("_id");
            int address = rows.getColumnIndexOrThrow("address");
            while (rows.moveToNext()) numbers.put(rows.getString(id), Objects.toString(rows.getString(address), ""));
        } catch (IllegalArgumentException e) {
            throw refused();
        }
        try (Cursor rows = query(THREADS, new String[]{"_id", "date", "message_count", "recipient_ids", "snippet", "read"},
                null, null, "date DESC")) {
            while (rows.moveToNext()) {
                if (!sink.isWanted()) return;
                if (rows.getInt(2) == 0) continue;
                Conversation.Builder conversation = Conversation.newBuilder().setId(rows.getLong(0)).setTimestampMs(rows.getLong(1))
                        .setSnippet(cut(rows.getString(4))).setUnread(rows.getInt(5) == 0);
                for (String recipientId : Objects.toString(rows.getString(3), "").trim().split(" ")) {
                    String number = Objects.toString(numbers.get(recipientId), "");
                    if (!number.isEmpty()) {
                        conversation.addParticipants(Participant.newBuilder().setPhoneNumber(number)
                                .setName(contacts.nameOf(number)));
                    }
                }
                sender.add(conversation.build());
            }
        }
        sender.finish();
    }

    /**
     * Sends one page of all conversations by id, because new messages get higher ones. Drafts are left out.
     * The response says if there are more.
     *
     * @param wanted the last message the server has; id 0 for none
     */
    void sync(SyncMessages wanted, BrowseSource.Sink sink) throws IOException, InterruptedException {
        List<TextMessage> page = new ArrayList<>();
        boolean more;
        try (Cursor rows = query(Telephony.Sms.CONTENT_URI,
                new String[]{"_id", "date", "type", "body", "address", "thread_id"},
                "_id>? AND type<>" + Telephony.Sms.MESSAGE_TYPE_DRAFT,
                new String[]{Long.toString(startOf(wanted))}, "_id ASC")) {
            while (page.size() < PAGE && rows.moveToNext()) {
                boolean isOutgoing = rows.getInt(2) != Telephony.Sms.MESSAGE_TYPE_INBOX;
                page.add(TextMessage.newBuilder().setId(rows.getLong(0)).setTimestampMs(rows.getLong(1))
                        .setIsOutgoing(isOutgoing)
                        .setText(cut(rows.getString(3)))
                        .setSenderNumber(isOutgoing ? "" : Objects.toString(rows.getString(4), ""))
                        .setConversationId(rows.getLong(5)).build());
            }
            more = page.size() == PAGE && rows.moveToNext();
        }
        boolean hasMore = more;
        ChunkedListSender<TextMessage> sender = new ChunkedListSender<>(sink, entries -> BrowseResponse.newBuilder()
                .setMessages(MessageList.newBuilder().addAllMessages(entries).setHasMore(hasMore)));
        for (TextMessage message : page) sender.add(message);
        sender.finish();
    }

    /**
     * The id after which the page starts.
     * On some phones the id of a deleted newest message is used again. Then later ones are found by their date.
     */
    private long startOf(SyncMessages wanted) throws BrowseException {
        long id = wanted.getAfterId();
        String afterTimestamp = Long.toString(wanted.getAfterTimestampMs());
        if (id == 0) return 0;
        String[] columns = {"_id"};
        try (Cursor row = query(Telephony.Sms.CONTENT_URI, columns, "_id=? AND date=?", new String[]{Long.toString(id), afterTimestamp}, null)) {
            if (row.moveToFirst()) return id;
        }
        try (Cursor row = query(Telephony.Sms.CONTENT_URI, columns, "date>?", new String[]{afterTimestamp},
                "_id ASC")) {
            return row.moveToFirst() ? Math.min(id, row.getLong(0) - 1) : id;
        }
    }

    /** Turns every refusal of the phone into a {@link BrowseException}. The caller closes the result. */
    private Cursor query(Uri uri, String[] columns, String where, String[] values, String order) throws BrowseException {
        Cursor rows;
        try {
            rows = resolver.query(uri, columns, where, values, order);
        } catch (RuntimeException e) {
            throw refused();
        }
        if (rows == null) throw refused();
        return rows;
    }

    private static BrowseException refused() {
        return new BrowseException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This phone does not give its messages to other apps.");
    }

    private static String cut(String text) {
        if (text == null) return "";
        return text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS) + "…";
    }
}
