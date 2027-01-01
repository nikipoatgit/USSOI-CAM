package com.github.nikipo.ussoi.browse;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;

/** Finds where the messages or calls begin that the server does not have yet. */
final class SyncStart {

    private SyncStart() {
    }

    /**
     * The id after which to read on.
     * On some phones the id of a deleted newest entry is used again. Then later ones are found by their date.
     *
     * @param table     has the columns {@code _id} and {@code date}
     * @param id        of the last entry the server has, 0 for none
     * @param timestamp of the same entry, in ms since 1970
     * @throws RuntimeException if the phone does not allow to read it
     */
    static long of(ContentResolver resolver, Uri table, long id, long timestamp) {
        if (id == 0) return 0;
        String[] columns = {"_id"};
        String date = Long.toString(timestamp);
        try (Cursor row = resolver.query(table, columns, "_id=? AND date=?", new String[]{Long.toString(id), date}, null)) {
            if (row != null && row.moveToFirst()) return id;
        }
        try (Cursor row = resolver.query(table, columns, "date>?", new String[]{date}, "_id ASC")) {
            return row != null && row.moveToFirst() ? Math.min(id, row.getLong(0) - 1) : id;
        }
    }
}
