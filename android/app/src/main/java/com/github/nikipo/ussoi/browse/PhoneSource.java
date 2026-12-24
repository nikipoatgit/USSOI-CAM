package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.storage.Settings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.BrowseReply;
import ussoi.v1.BrowseRequest;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;

/**
 * The data of this phone, for one session. Passes each request to the reader for its kind.
 * Does not check what the user allows; {@link BrowseRun} does that before.
 */
final class PhoneSource implements BrowseSource {

    private final SharedFiles files;
    private final MessageReader messages;
    private final ContactReader contacts;
    private final NotificationHistory history;
    /** Gets notifications after they were listed once. */
    private final Consumer<Notification> later;

    /**
     * @param later gets each notification that comes or changes after the first list, on the thread of the history
     */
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
                files.list(request.getListFolder().getPath(), request.getKnown(), sink);
                break;
            case LIST_CONVERSATIONS:
                messages.conversations(request.getKnown(), sink);
                break;
            case SYNC_MESSAGES:
                messages.sync(request.getSyncMessages(), sink);
                break;
            case LIST_NOTIFICATIONS:
                notifications(request.getListNotifications().getAfterId(), sink);
                break;
            case LIST_CONTACTS:
                contacts.list(request.getKnown(), sink);
                break;
            default:
                throw new IllegalArgumentException("Unknown request");
        }
    }

    /**
     * Sends the notifications after an id, and the ids of all that still show. From then on the session also gets later
     * ones.
     *
     * @param afterId the last one the server has, 0 for none
     */
    private void notifications(long afterId, Sink sink) throws IOException, InterruptedException {
        List<Notification> all = history.listen(later);
        List<Long> showing = new ArrayList<>();
        for (Notification notification : all) if (notification.getShowing()) showing.add(notification.getId());
        Parts<Notification> parts = new Parts<>(sink, entries -> BrowseReply.newBuilder()
                .setNotifications(NotificationList.newBuilder().addAllNotifications(entries).addAllShowingIds(showing)));
        for (Notification notification : all) if (notification.getId() > afterId) parts.add(notification);
        parts.finish();
    }

    @Override
    public void close() {
        history.forget(later);
    }
}
