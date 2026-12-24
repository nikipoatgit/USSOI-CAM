package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.storage.Settings;

import java.io.IOException;
import java.util.function.Consumer;

import ussoi.v1.BrowseReply;
import ussoi.v1.BrowseRequest;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;

/** The data of this phone, for one session. */
final class PhoneSource implements BrowseSource {

    private final SharedFiles files;
    private final MessageReader messages;
    private final ContactReader contacts;
    private final NotificationHistory history;
    private final Consumer<Notification> later;

    PhoneSource(Context context, Settings settings, SharedFiles files, Consumer<Notification> later) {
        this.files = files;
        this.later = later;
        contacts = new ContactReader(context, settings);
        messages = new MessageReader(context, contacts);
        history = NotificationHistory.of(context);
    }

    @Override
    public void read(BrowseRequest request, Sink sink) throws IOException, InterruptedException {
        switch (request.getWhatCase()) {
            case LIST_FOLDER:
                files.list(request.getListFolder().getPath(), sink);
                break;
            case LIST_CONVERSATIONS:
                messages.conversations(sink);
                break;
            case LIST_MESSAGES:
                messages.messages(request.getListMessages(), sink);
                break;
            case LIST_NOTIFICATIONS:
                Parts<Notification> parts = new Parts<>(sink, entries -> BrowseReply.newBuilder()
                        .setNotifications(NotificationList.newBuilder().addAllNotifications(entries)));
                for (Notification notification : history.listen(later)) parts.add(notification);
                parts.finish();
                break;
            case LIST_CONTACTS:
                contacts.list(sink);
                break;
            default:
                throw new IllegalArgumentException("Unknown request");
        }
    }

    @Override
    public void close() {
        history.forget(later);
    }
}
