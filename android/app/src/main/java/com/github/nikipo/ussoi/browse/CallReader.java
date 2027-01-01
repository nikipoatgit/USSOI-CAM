package com.github.nikipo.ussoi.browse;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.provider.CallLog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import ussoi.v1.BrowseResponse;
import ussoi.v1.Call;
import ussoi.v1.CallList;
import ussoi.v1.ErrorCode;
import ussoi.v1.SyncCalls;

/**
 * The call log of the phone. Android keeps only the newest calls, often 500; the server keeps those it has seen.
 * Belongs to one session and its thread.
 */
final class CallReader {

    /** Calls in one answer to a request. */
    private static final int PAGE = 500;

    private final ContentResolver resolver;
    private final ContactReader contacts;

    CallReader(Context context, ContactReader contacts) {
        resolver = context.getContentResolver();
        this.contacts = contacts;
    }

    /**
     * Sends one page of calls by id, because new ones get higher ids. The response says if there are more.
     *
     * @param wanted the last call the server has; id 0 for none
     * @throws BrowseException if the phone does not give out its call log
     */
    void sync(SyncCalls wanted, BrowseSource.Sink sink) throws IOException, InterruptedException {
        List<Call> page = new ArrayList<>();
        boolean more;
        try (Cursor rows = query(wanted)) {
            while (page.size() < PAGE && rows.moveToNext()) {
                boolean isShown = rows.getInt(5) == CallLog.Calls.PRESENTATION_ALLOWED;
                String number = isShown ? Objects.toString(rows.getString(4), "") : "";
                page.add(Call.newBuilder().setId(rows.getLong(0)).setTimestampMs(rows.getLong(1))
                        .setType(type(rows.getInt(2))).setDurationS((int) Math.max(0, rows.getLong(3)))
                        .setPhoneNumber(number).setName(contacts.nameOf(number)).build());
            }
            more = page.size() == PAGE && rows.moveToNext();
        }
        ChunkedListSender<Call> sender = new ChunkedListSender<>(sink, entries -> BrowseResponse.newBuilder()
                .setCalls(CallList.newBuilder().addAllCalls(entries).setHasMore(more)));
        for (Call call : page) sender.add(call);
        sender.finish();
    }

    private Cursor query(SyncCalls wanted) throws BrowseException {
        Cursor rows;
        try {
            long start = SyncStart.of(resolver, CallLog.Calls.CONTENT_URI, wanted.getAfterId(), wanted.getAfterTimestampMs());
            rows = resolver.query(CallLog.Calls.CONTENT_URI, new String[]{CallLog.Calls._ID, CallLog.Calls.DATE,
                            CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.NUMBER, CallLog.Calls.NUMBER_PRESENTATION},
                    CallLog.Calls._ID + ">?", new String[]{Long.toString(start)}, CallLog.Calls._ID + " ASC");
        } catch (RuntimeException e) {
            rows = null;
        }
        if (rows == null) {
            throw new BrowseException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This phone does not give its call log to other apps.");
        }
        return rows;
    }

    /** Translates Android's number. One that is not known stays unspecified. */
    static Call.Type type(int android) {
        switch (android) {
            case CallLog.Calls.INCOMING_TYPE:
                return Call.Type.TYPE_INCOMING;
            case CallLog.Calls.OUTGOING_TYPE:
                return Call.Type.TYPE_OUTGOING;
            case CallLog.Calls.MISSED_TYPE:
                return Call.Type.TYPE_MISSED;
            case CallLog.Calls.VOICEMAIL_TYPE:
                return Call.Type.TYPE_VOICEMAIL;
            case CallLog.Calls.REJECTED_TYPE:
                return Call.Type.TYPE_REJECTED;
            case CallLog.Calls.BLOCKED_TYPE:
                return Call.Type.TYPE_BLOCKED;
            case CallLog.Calls.ANSWERED_EXTERNALLY_TYPE:
                return Call.Type.TYPE_ANSWERED_ELSEWHERE;
            default:
                return Call.Type.TYPE_UNSPECIFIED;
        }
    }
}
