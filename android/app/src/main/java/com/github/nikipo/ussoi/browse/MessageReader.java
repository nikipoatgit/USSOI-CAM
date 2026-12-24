package com.github.nikipo.ussoi.browse;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import ussoi.v1.BrowseReply;
import ussoi.v1.Conversation;
import ussoi.v1.ConversationList;
import ussoi.v1.ErrorCode;
import ussoi.v1.ListMessages;
import ussoi.v1.MessageList;
import ussoi.v1.Person;
import ussoi.v1.TextMessage;

/** SMS, as Android's own store has them. */
final class MessageReader {

    private static final int PAGE = 50;
    private static final int MAX_CHARS = 20_000;
    /** Not in Android's public list, but on every phone. "simple" gives one row for each conversation. */
    private static final Uri THREADS = Uri.parse("content://mms-sms/conversations?simple=true");
    private static final Uri ADDRESSES = Uri.parse("content://mms-sms/canonical-addresses");

    private final ContentResolver resolver;
    private final ContactReader contacts;

    MessageReader(Context context, ContactReader contacts) {
        resolver = context.getContentResolver();
        this.contacts = contacts;
    }

    void conversations(BrowseSource.Sink sink) throws IOException, InterruptedException {
        Parts<Conversation> parts = new Parts<>(sink, entries -> BrowseReply.newBuilder()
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
                Conversation.Builder conversation = Conversation.newBuilder().setId(rows.getLong(0)).setAtMs(rows.getLong(1))
                        .setSnippet(cut(rows.getString(4))).setUnread(rows.getInt(5) == 0);
                for (String person : Objects.toString(rows.getString(3), "").trim().split(" ")) {
                    String number = Objects.toString(numbers.get(person), "");
                    if (!number.isEmpty()) {
                        conversation.addPeople(Person.newBuilder().setNumber(number).setName(contacts.nameOf(number)));
                    }
                }
                parts.add(conversation.build());
            }
        }
        parts.finish();
    }

    void messages(ListMessages wanted, BrowseSource.Sink sink) throws IOException, InterruptedException {
        List<String> values = new ArrayList<>();
        String where = "thread_id=? AND type<>" + Telephony.Sms.MESSAGE_TYPE_DRAFT;
        values.add(Long.toString(wanted.getConversationId()));
        if (wanted.getBeforeId() != 0) {
            // By date, because messages from a restored backup have new ids.
            String date = dateOf(wanted.getBeforeId());
            where += " AND (date<? OR date=? AND _id<?)";
            values.add(date);
            values.add(date);
            values.add(Long.toString(wanted.getBeforeId()));
        }
        List<TextMessage> page = new ArrayList<>();
        boolean more;
        try (Cursor rows = query(Telephony.Sms.CONTENT_URI, new String[]{"_id", "date", "type", "body", "address"}, where,
                values.toArray(new String[0]), "date DESC, _id DESC")) {
            while (page.size() < PAGE && rows.moveToNext()) {
                boolean sent = rows.getInt(2) != Telephony.Sms.MESSAGE_TYPE_INBOX;
                page.add(TextMessage.newBuilder().setId(rows.getLong(0)).setAtMs(rows.getLong(1)).setSent(sent)
                        .setText(cut(rows.getString(3))).setNumber(sent ? "" : Objects.toString(rows.getString(4), "")).build());
            }
            more = page.size() == PAGE && rows.moveToNext();
        }
        boolean older = more;
        Parts<TextMessage> parts = new Parts<>(sink, entries -> BrowseReply.newBuilder()
                .setMessages(MessageList.newBuilder().addAllMessages(entries).setMore(older)));
        for (TextMessage message : page) parts.add(message);
        parts.finish();
    }

    private String dateOf(long id) throws BrowseException {
        try (Cursor row = query(Telephony.Sms.CONTENT_URI, new String[]{"date"}, "_id=?", new String[]{Long.toString(id)}, null)) {
            if (row.moveToFirst()) return row.getString(0);
        }
        throw new BrowseException(ErrorCode.ERROR_CODE_NOT_FOUND, "The messages have changed. Open the conversation again.");
    }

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
