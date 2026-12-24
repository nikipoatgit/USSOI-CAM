package com.github.nikipo.ussoi.browse;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Email;
import android.provider.ContactsContract.CommonDataKinds.Phone;

import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.system.Permissions;

import com.google.protobuf.ByteString;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import ussoi.v1.BrowseResponse;
import ussoi.v1.Contact;
import ussoi.v1.ContactList;
import ussoi.v1.ErrorCode;

/**
 * Names, numbers and e-mail addresses from the contacts of the phone.
 * Belongs to one session and its thread. Also gives {@link MessageReader} the names for its numbers.
 */
final class ContactReader {

    /** Characters that only format a number, such as spaces and brackets. */
    private static final Pattern NOT_DIALLED = Pattern.compile("[^0-9+*#]");

    private final Context context;
    private final ContentResolver resolver;
    private final Settings settings;
    /** Names found so far by number. Empty text for a number without a contact. */
    private final Map<String, String> names = new HashMap<>();

    ContactReader(Context context, Settings settings) {
        this.context = context;
        this.resolver = context.getContentResolver();
        this.settings = settings;
    }

    /**
     * Sends all contacts that have a number or an e-mail address, sorted by name.
     *
     * @param knownFingerprint fingerprint of the list the server has, empty for none
     * @throws BrowseException if the phone does not give out its contacts
     */
    void list(ByteString knownFingerprint, BrowseSource.Sink sink) throws IOException, InterruptedException {
        ChunkedListSender<Contact> sender = new ChunkedListSender<>(sink, knownFingerprint,
                entries -> BrowseResponse.newBuilder().setContacts(ContactList.newBuilder().addAllContacts(entries)));
        String[] columns = {ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1};
        try (Cursor rows = resolver.query(ContactsContract.Data.CONTENT_URI, columns,
                ContactsContract.Data.MIMETYPE + " IN (?,?)", new String[]{Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE},
                ContactsContract.Data.SORT_KEY_PRIMARY + ", " + ContactsContract.Data.CONTACT_ID)) {
            if (rows == null) throw new BrowseException(ErrorCode.ERROR_CODE_INTERNAL, "This phone does not give out its contacts.");
            Contact.Builder contact = null;
            // The same number is often stored by several accounts, written differently.
            Set<String> seen = new HashSet<>();
            while (rows.moveToNext()) {
                if (!sink.isWanted()) return;
                long id = rows.getLong(0);
                if (contact == null || contact.getId() != id) {
                    if (contact != null) sender.add(contact.build());
                    contact = Contact.newBuilder().setId(id).setName(Objects.toString(rows.getString(1), ""));
                    seen.clear();
                }
                String value = Objects.toString(rows.getString(3), "");
                boolean isPhone = Phone.CONTENT_ITEM_TYPE.equals(rows.getString(2));
                if (value.isEmpty() || !seen.add(isPhone ? NOT_DIALLED.matcher(value).replaceAll("") : value)) continue;
                if (isPhone) contact.addPhoneNumbers(value);
                else contact.addEmails(value);
            }
            if (contact != null) sender.add(contact.build());
        }
        sender.finish();
    }

    /**
     * Finds the name of a contact by number.
     *
     * @param number as the messages have it; may also be the name of a sender
     * @return empty if unknown, or if contacts are not allowed
     */
    String nameOf(String number) {
        if (number.isEmpty() || !settings.isShared(Settings.Shared.CONTACTS)
                || !Permissions.has(context, Settings.Shared.CONTACTS)) return "";
        String known = names.get(number);
        if (known != null) return known;
        String name = "";
        try (Cursor row = resolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(number)), new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (row != null && row.moveToFirst()) name = Objects.toString(row.getString(0), "");
        } catch (RuntimeException e) {
            // Senders such as "MyBank" are not numbers, and some phones refuse to look those up.
        }
        names.put(number, name);
        return name;
    }
}
