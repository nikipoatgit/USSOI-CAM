package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.system.Permissions;

import ussoi.v1.BrowseAccess;

/** What the user of this phone allows an admin to see, and whether Android allows it too. */
final class BrowseAccessReader {

    private BrowseAccessReader() {
    }

    /**
     * Reads the current state of all kinds.
     * Off wins over a missing permission. Without {@code personalData} all but files are always off.
     */
    static BrowseAccess of(Context context, Settings settings) {
        return BrowseAccess.newBuilder()
                .setFiles(state(context, settings, Settings.Shared.FILES))
                .setMessages(state(context, settings, Settings.Shared.MESSAGES))
                .setCalls(state(context, settings, Settings.Shared.CALLS))
                .setNotifications(state(context, settings, Settings.Shared.NOTIFICATIONS))
                .setContacts(state(context, settings, Settings.Shared.CONTACTS))
                .build();
    }

    /** What is left for a server that cannot encrypt: files, as in 3.0.0, and nothing personal. */
    static BrowseAccess onlyFiles(BrowseAccess access) {
        BrowseAccess.State off = BrowseAccess.State.STATE_OFF;
        return access.toBuilder().setMessages(off).setCalls(off).setNotifications(off).setContacts(off).build();
    }

    /** The state of one kind. */
    private static BrowseAccess.State state(Context context, Settings settings, Settings.Shared what) {
        if (!settings.isShared(what)) return BrowseAccess.State.STATE_OFF;
        return Permissions.has(context, what) ? BrowseAccess.State.STATE_READY : BrowseAccess.State.STATE_NO_PERMISSION;
    }
}
