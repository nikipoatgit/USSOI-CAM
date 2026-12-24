package ussoi.api;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import ussoi.auth.Role;
import ussoi.browse.Browse;
import ussoi.browse.Visits;
import ussoi.browse.Visits.Visit;
import ussoi.db.EventLog;
import ussoi.db.PhoneData;
import ussoi.db.PhoneData.Place;
import ussoi.db.PhoneData.SavedList;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.relay.Relays;
import ussoi.v1.BrowseReply;
import ussoi.v1.ContactList;
import ussoi.v1.ConversationList;
import ussoi.v1.Folder;
import ussoi.v1.MessageList;
import ussoi.v1.NotificationList;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * What was saved of a phone, for an admin who gave the password. The entries come as the phone would send them.
 * It also works while the phone is offline. The {@code browseId} of a call must belong to the same login, see
 * {@link Visits}. {@link BrowseApi} creates it.
 */
final class SavedDataApi {
    /** Messages or notifications in one answer. One more is read, to know whether there are more. */
    private static final int PAGE = 100;

    private final Visits visits;
    private final PhoneData saved;
    private final Relays<Browse> browses;
    private final EventLog events;

    SavedDataApi(Visits visits, PhoneData saved, Relays<Browse> browses, EventLog events) {
        this.visits = visits;
        this.saved = saved;
        this.browses = browses;
        this.events = events;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    void register(Routes routes) {
        routes.secured("/api/admin/browse/saved", Role.ADMIN, this::read);
        routes.secured("/api/admin/browse/forget", Role.ADMIN, this::forget);
    }

    /**
     * Answers with one saved list, or with a page of messages or notifications, and logs what was looked at. The field
     * {@code what} chooses. {@code beforeAt} and {@code beforeId} ask for older entries.
     */
    private CompletableFuture<Reply> read(Call call) {
        String deviceId = visit(call).deviceId();
        String id = call.text("browseId", Call.MAX_NAME);
        String what = call.text("what", Call.MAX_NAME);
        Place before = call.body().hasNonNull("beforeId")
                ? new Place(call.body().path("beforeAt").asLong(), call.body().path("beforeId").asLong()) : Place.NEWEST;
        return switch (what) {
            case "folder" -> {
                String path = call.body().path("path").asText("");
                if (path.length() > BrowseApi.MAX_PATH) throw new ApiException(400, "\"path\" is too long.");
                yield list(id, "files", deviceId, PhoneData.FOLDER, path);
            }
            case "contacts" -> list(id, "contacts", deviceId, PhoneData.CONTACTS, "");
            case "conversations" -> list(id, "messages", deviceId, PhoneData.CONVERSATIONS, "")
                    .thenCombine(saved.lastMessage(deviceId), SavedDataApi::withLast);
            case "messages" -> {
                visits.looks(id, "messages");
                yield saved.messages(deviceId, call.body().path("conversationId").asLong(), before, PAGE + 1)
                        .thenApply(found -> answer(BrowseReply.newBuilder().setMessages(MessageList.newBuilder()
                                .addAllMessages(page(found)).setMore(found.size() > PAGE)), 0));
            }
            case "notifications" -> {
                visits.looks(id, "notifications");
                yield saved.notifications(deviceId, before, PAGE + 1)
                        .thenApply(found -> answer(BrowseReply.newBuilder().setNotifications(
                                NotificationList.newBuilder().addAllNotifications(page(found))), 0, found.size() > PAGE))
                        .thenCombine(saved.lastNotification(deviceId), SavedDataApi::withLast);
            }
            default -> throw new ApiException(400, "\"what\" is not valid.");
        };
    }

    /** Deletes all that is saved of the phone and ends the browsing. */
    private CompletableFuture<Reply> forget(Call call) {
        Visit visit = visit(call);
        // Else what is on its way would be saved again.
        browses.end(call.text("browseId", Call.MAX_NAME), "The saved data was deleted.");
        events.addSent("forget_saved_data", "", visit.deviceId(), visit.userId());
        return saved.forget(visit.deviceId()).thenApply(done -> Reply.ok());
    }

    /** Finds the visit of the call, or refuses with 404 if it is not of this login. */
    private Visit visit(Call call) {
        return visits.ofLogin(call.text("browseId", Call.MAX_NAME), call.session().tokenHash())
                .orElseThrow(() -> new ApiException(404, "This has ended. Open it again."));
    }

    /**
     * Answers with a saved list, or an empty reply with savedAt 0 if it was never seen.
     *
     * @param seen the kind of data for the log
     * @param kind the kind of list in {@link PhoneData}
     */
    private CompletableFuture<Reply> list(String id, String seen, String deviceId, String kind, String key) {
        visits.looks(id, seen);
        return saved.list(deviceId, kind, key).thenApply(found -> found.map(list -> answer(reply(kind, list), list.savedAt()))
                .orElseGet(() -> answer(BrowseReply.newBuilder(), 0)));
    }

    /** Puts a saved list into the message that the phone would send. */
    private static BrowseReply.Builder reply(String kind, SavedList list) {
        BrowseReply.Builder reply = BrowseReply.newBuilder().setFingerprint(ByteString.copyFrom(list.fingerprint()));
        try {
            return switch (kind) {
                case PhoneData.FOLDER -> reply.setFolder(Folder.parseFrom(list.data()));
                case PhoneData.CONTACTS -> reply.setContacts(ContactList.parseFrom(list.data()));
                default -> reply.setConversations(ConversationList.parseFrom(list.data()));
            };
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("a saved list is damaged", e);
        }
    }

    private static <T> List<T> page(List<T> found) {
        return found.subList(0, Math.min(PAGE, found.size()));
    }

    private static Reply answer(BrowseReply.Builder reply, long savedAt) {
        return answer(reply, savedAt, reply.getMessages().getMore());
    }

    /**
     * Makes the JSON answer. The message goes in as base64.
     *
     * @param savedAt in ms since 1970, or 0 if it does not apply
     */
    private static Reply answer(BrowseReply.Builder reply, long savedAt, boolean more) {
        return Reply.of(Reply.object().put("reply", Base64.getEncoder().encodeToString(reply.build().toByteArray()))
                .put("savedAt", savedAt).put("more", more));
    }

    /** Adds the last saved entry, from where the phone goes on. */
    private static Reply withLast(Reply reply, Optional<Place> last) {
        ((ObjectNode) reply.body()).put("lastId", last.map(Place::id).orElse(0L)).put("lastAt", last.map(Place::at).orElse(0L));
        return reply;
    }
}
