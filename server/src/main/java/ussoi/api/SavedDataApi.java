package ussoi.api;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import ussoi.auth.FrameCipher;
import ussoi.auth.Role;
import ussoi.browse.BrowseGrantRegistry;
import ussoi.browse.BrowseGrantRegistry.Grant;
import ussoi.browse.BrowseSession;
import ussoi.db.EventLog;
import ussoi.db.SavedDataStore;
import ussoi.db.SavedDataStore.Cursor;
import ussoi.db.SavedDataStore.SavedList;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.relay.RelayRegistry;
import ussoi.v1.BrowseResponse;
import ussoi.v1.CallList;
import ussoi.v1.ContactList;
import ussoi.v1.ConversationList;
import ussoi.v1.FolderListing;
import ussoi.v1.MessageList;
import ussoi.v1.NotificationList;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * What was saved of a phone, for an admin who gave the password. The entries come as the phone would send them,
 * encrypted with the key of the browser.
 * It also works while the phone is offline. The {@code browseSessionId} of a request must belong to the same login, see
 * {@link BrowseGrantRegistry}. {@link BrowseApi} creates it.
 */
final class SavedDataApi {
    /** Messages, calls or notifications in one answer. One more is read, to know whether there are more. */
    private static final int PAGE = 100;

    /**
     * What was found.
     *
     * @param savedAt in ms since 1970, or 0 if it does not apply
     * @param last the last saved entry, from where the phone goes on, or {@code null} if it does not apply
     */
    private record Found(BrowseResponse.Builder response, long savedAt, boolean hasMore, Cursor last) {
        Found(BrowseResponse.Builder response, long savedAt, boolean hasMore) {
            this(response, savedAt, hasMore, null);
        }

        Found withLast(Optional<Cursor> last) {
            return new Found(response, savedAt, hasMore, last.orElse(new Cursor(0, 0)));
        }

        /** Makes the JSON answer. The message goes in encrypted, as base64. */
        ApiResponse answer(byte[] browserKey) {
            ObjectNode json = ApiResponse.object()
                    .put("response", Base64.getEncoder().encodeToString(FrameCipher.sealSaved(browserKey, response.build().toByteArray())))
                    .put("savedAt", savedAt).put("hasMore", hasMore);
            return ApiResponse.of(last == null ? json : json.put("lastId", last.id()).put("lastTimestamp", last.timestamp()));
        }
    }

    private final BrowseGrantRegistry grants;
    private final SavedDataStore saved;
    private final RelayRegistry<BrowseSession> browseSessions;
    private final EventLog events;

    SavedDataApi(BrowseGrantRegistry grants, SavedDataStore saved, RelayRegistry<BrowseSession> browseSessions,
                 EventLog events) {
        this.grants = grants;
        this.saved = saved;
        this.browseSessions = browseSessions;
        this.events = events;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    void register(Routes routes) {
        routes.secured("/api/admin/browse/saved-data", Role.ADMIN, this::read);
        routes.secured("/api/admin/browse/delete-saved-data", Role.ADMIN, this::deleteSavedData);
    }

    /**
     * Answers with one saved list, or with a page of messages, calls or notifications, and logs what was looked at. The field
     * {@code type} chooses. {@code beforeTimestamp} and {@code beforeId} ask for older entries.
     */
    private CompletableFuture<ApiResponse> read(ApiRequest request) {
        Grant grant = grant(request);
        String deviceId = grant.deviceId();
        String id = request.text("browseSessionId", ApiRequest.MAX_NAME);
        String type = request.text("type", ApiRequest.MAX_NAME);
        Cursor before = request.body().hasNonNull("beforeId")
                ? new Cursor(request.body().path("beforeTimestamp").asLong(), request.body().path("beforeId").asLong())
                : Cursor.NEWEST;
        CompletableFuture<Found> found = switch (type) {
            case "folder" -> {
                String path = request.body().path("path").asText("");
                if (path.length() > BrowseApi.MAX_PATH) throw new ApiException(400, "\"path\" is too long.");
                yield list(id, "files", deviceId, SavedDataStore.FOLDER, path);
            }
            case "contacts" -> list(id, "contacts", deviceId, SavedDataStore.CONTACTS, "");
            case "conversations" -> list(id, "messages", deviceId, SavedDataStore.CONVERSATIONS, "")
                    .thenCombine(saved.lastMessage(deviceId), Found::withLast);
            case "messages" -> {
                grants.logAccess(id, "messages");
                yield saved.messages(deviceId, request.body().path("conversationId").asLong(), before, PAGE + 1)
                        .thenApply(messages -> new Found(BrowseResponse.newBuilder().setMessages(MessageList.newBuilder()
                                .addAllMessages(page(messages)).setHasMore(messages.size() > PAGE)), 0, messages.size() > PAGE));
            }
            case "calls" -> {
                grants.logAccess(id, "calls");
                yield saved.calls(deviceId, before, PAGE + 1)
                        .thenApply(calls -> new Found(BrowseResponse.newBuilder().setCalls(CallList.newBuilder()
                                .addAllCalls(page(calls))), 0, calls.size() > PAGE))
                        .thenCombine(saved.lastCall(deviceId), Found::withLast);
            }
            case "notifications" -> {
                grants.logAccess(id, "notifications");
                yield saved.notifications(deviceId, before, PAGE + 1)
                        .thenApply(notes -> new Found(BrowseResponse.newBuilder().setNotifications(
                                NotificationList.newBuilder().addAllNotifications(page(notes))), 0, notes.size() > PAGE))
                        .thenCombine(saved.lastNotification(deviceId), Found::withLast);
            }
            default -> throw new ApiException(400, "\"type\" is not valid.");
        };
        return found.thenApply(data -> data.answer(grant.browserKey()));
    }

    /** Deletes all that is saved of the phone and ends the browsing. */
    private CompletableFuture<ApiResponse> deleteSavedData(ApiRequest request) {
        Grant grant = grant(request);
        // Else what is on its way would be saved again.
        browseSessions.end(request.text("browseSessionId", ApiRequest.MAX_NAME), "The saved data was deleted.");
        events.addSent("forget_saved_data", "", grant.deviceId(), grant.userId());
        return saved.deleteSavedData(grant.deviceId()).thenApply(done -> ApiResponse.ok());
    }

    /** Finds the grant of the request, or refuses with 404 if it is not of this login. */
    private Grant grant(ApiRequest request) {
        return grants.ofLogin(request.text("browseSessionId", ApiRequest.MAX_NAME), request.session().tokenHash())
                .orElseThrow(() -> new ApiException(404, "This has ended. Open it again."));
    }

    /**
     * Answers with a saved list, or an empty response with savedAt 0 if it was never seen.
     *
     * @param seen the kind of data for the log
     * @param kind the kind of list in {@link SavedDataStore}
     */
    private CompletableFuture<Found> list(String id, String seen, String deviceId, String kind, String key) {
        grants.logAccess(id, seen);
        return saved.list(deviceId, kind, key).thenApply(found -> found
                .map(list -> new Found(response(kind, list), list.savedAt(), false))
                .orElseGet(() -> new Found(BrowseResponse.newBuilder(), 0, false)));
    }

    /** Puts a saved list into the message that the phone would send. */
    private static BrowseResponse.Builder response(String kind, SavedList list) {
        BrowseResponse.Builder response = BrowseResponse.newBuilder()
                .setFingerprint(ByteString.copyFrom(list.fingerprint()));
        try {
            return switch (kind) {
                case SavedDataStore.FOLDER -> response.setFolder(FolderListing.parseFrom(list.data()));
                case SavedDataStore.CONTACTS -> response.setContacts(ContactList.parseFrom(list.data()));
                default -> response.setConversations(ConversationList.parseFrom(list.data()));
            };
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("a saved list is damaged", e);
        }
    }

    private static <T> List<T> page(List<T> found) {
        return found.subList(0, Math.min(PAGE, found.size()));
    }
}
