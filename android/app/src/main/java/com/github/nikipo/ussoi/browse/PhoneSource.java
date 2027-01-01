package com.github.nikipo.ussoi.browse;

import android.content.Context;

import com.github.nikipo.ussoi.storage.Settings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;

/**
 * The data of this phone, for one session. Passes each request to the reader for its kind.
 * Does not check what the user allows; {@link BrowseSession} does that before.
 */
final class PhoneSource implements BrowseSource {

    private final SharedFiles files;
    private final MessageReader messages;
    private final CallReader calls;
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
        calls = new CallReader(context, contacts);
        history = NotificationHistory.of(context);
    }

    @Override
    public void read(BrowseRequest request, Sink sink) throws IOException, InterruptedException {
        switch (request.getQueryCase()) {
            case LIST_FOLDER:
                files.list(request.getListFolder().getPath(), request.getKnownFingerprint(), sink);
                break;
            case LIST_CONVERSATIONS:
                messages.conversations(request.getKnownFingerprint(), sink);
                break;
            case SYNC_MESSAGES:
                messages.sync(request.getSyncMessages(), sink);
                break;
            case SYNC_CALLS:
                calls.sync(request.getSyncCalls(), sink);
                break;
            case LIST_NOTIFICATIONS:
                notifications(request.getListNotifications().getAfterId(), sink);
                break;
            case LIST_CONTACTS:
                contacts.list(request.getKnownFingerprint(), sink);
                break;
            default:
                throw new IllegalArgumentException("Unknown request");
        }
    }

    /**
     * Sends the notifications after an id, and the ids of all that are still active. From then on the session also gets
     * later ones.
     *
     * @param afterId the last one the server has, 0 for none
     */
    private void notifications(long afterId, Sink sink) throws IOException, InterruptedException {
        List<Notification> all = history.listen(later);
        List<Long> activeIds = new ArrayList<>();
        for (Notification notification : all) if (notification.getIsActive()) activeIds.add(notification.getId());
        ChunkedListSender<Notification> sender = new ChunkedListSender<>(sink, entries -> BrowseResponse.newBuilder()
                .setNotifications(NotificationList.newBuilder().addAllNotifications(entries).addAllActiveIds(activeIds)));
        for (Notification notification : all) if (notification.getId() > afterId) sender.add(notification);
        sender.finish();
    }

    @Override
    public void close() {
        history.forget(later);
    }
}
