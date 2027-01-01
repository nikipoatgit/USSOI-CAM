package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.UpdateChecker;
import ussoi.Version;
import ussoi.auth.Passwords;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.db.TwoStepStore;
import ussoi.db.UserStore;
import ussoi.db.UserStore.Rooms;
import ussoi.db.UserStore.User;
import ussoi.device.Browser;
import ussoi.device.DeviceRegistry;
import ussoi.device.DeviceSession;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.tunnel.TunnelRegistry;
import ussoi.ws.LoginSocketRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Users, devices, live connections and updates of the server, for admins only. A change counts at once: it also ends the open connections that
 * are no longer allowed.
 */
public final class AdminApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final UserStore users;
    private final DeviceStore store;
    private final DeviceRegistry devices;
    private final TunnelRegistry tunnels;
    private final LoginSocketRegistry logins;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;
    private final UpdateChecker updates;
    private final TwoStepStore twoStep;

    public AdminApi(UserStore users, DeviceStore store, DeviceRegistry devices, TunnelRegistry tunnels,
                    LoginSocketRegistry logins, Passwords passwords, EventLog events, SealedRequests sealed,
                    UpdateChecker updates, TwoStepStore twoStep) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.tunnels = tunnels;
        this.logins = logins;
        this.passwords = passwords;
        this.events = events;
        this.sealed = sealed;
        this.updates = updates;
        this.twoStep = twoStep;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/users/list", Role.ADMIN, this::listUsers);
        routes.secured("/api/admin/users/create", Role.ADMIN,
                sealed.opened("/api/admin/users/create", this::createUser));
        routes.secured("/api/admin/users/delete", Role.ADMIN, this::deleteUser);
        routes.secured("/api/admin/users/set-password", Role.ADMIN,
                sealed.opened("/api/admin/users/set-password", this::setPassword));
        routes.secured("/api/admin/users/set-rooms", Role.ADMIN, this::setRooms);
        routes.secured("/api/admin/devices/delete", Role.ADMIN, this::deleteDevice);
        routes.secured("/api/admin/connections/list", Role.ADMIN, this::listConnections);
        routes.secured("/api/admin/updates/get", Role.ADMIN, this::showUpdate);
    }

    /** Answers with the version of this server and the newer one, null if none is known. */
    private CompletableFuture<ApiResponse> showUpdate(ApiRequest request) {
        return CompletableFuture.completedFuture(ApiResponse.of(ApiResponse.object()
                .put("version", Version.SERVER).put("newerVersion", updates.newer())));
    }

    /** Answers with all users and the rooms they may enter. */
    private CompletableFuture<ApiResponse> listUsers(ApiRequest request) {
        return users.list().thenCombine(users.selectedRooms(), (all, selected) -> twoStep.users().thenApply(needCode -> {
            ArrayNode result = ApiResponse.array();
            for (User u : all) {
                List<String> rooms = u.role() == Role.ADMIN ? null : selected.get(u.userId());
                ObjectNode node = result.addObject().put("userId", u.userId()).put("name", u.name())
                        .put("role", u.role().json()).put("createdAt", u.createdAt()).put("allRooms", rooms == null)
                        .put("twoStep", needCode.contains(u.userId()));
                ArrayNode keys = node.putArray("roomKeys");
                if (rooms != null) rooms.forEach(keys::add);
            }
            return ApiResponse.of(result);
        })).thenCompose(response -> response);
    }

    /** Adds a user. An admin always gets all rooms, for others the request must name them. */
    private CompletableFuture<ApiResponse> createUser(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        String name = request.text("name", ApiRequest.MAX_NAME);
        String password = request.raw("password", UserApi.MAX_PASSWORD);
        Role role = Role.parse(request.text("role", 16))
                .orElseThrow(() -> new ApiException(400, "The role must be admin, operator or viewer."));
        Rooms rooms = role == Role.ADMIN ? Rooms.ALL : rooms(request);
        UserApi.requireStrong(password);
        return passwords.hash(password)
                .thenCompose(hash -> users.add(new User(userId, name, role, System.currentTimeMillis(), hash), rooms))
                .thenApply(added -> {
                    if (!added) throw new ApiException(409, "A user with this id already exists.");
                    record(request, "added user " + userId + " as " + role.json() + " for " + describe(rooms), null);
                    return ApiResponse.ok();
                });
    }

    /** Changes the rooms of a user. The user's pages connect again and open serial tools end. */
    private CompletableFuture<ApiResponse> setRooms(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        Rooms rooms = rooms(request);
        return users.setRooms(userId, rooms).thenApply(found -> {
            if (!found) throw new ApiException(404, "There is no such user.");
            logins.recheckUser(userId);
            tunnels.closeUser(userId);
            record(request, "gave user " + userId + " " + describe(rooms), null);
            return ApiResponse.ok();
        });
    }

    /** Reads the rooms from the request. They must be said, so that nobody gets all rooms by a forgotten field. */
    private static Rooms rooms(ApiRequest request) {
        JsonNode all = request.body().path("allRooms");
        JsonNode keys = request.body().path("roomKeys");
        if (!all.isBoolean() || !all.booleanValue() && !keys.isArray()) {
            throw new ApiException(400, "Choose the rooms of this user.");
        }
        if (all.booleanValue()) return Rooms.ALL;
        List<String> result = new ArrayList<>();
        keys.forEach(key -> result.add(key.asText()));
        return new Rooms(false, result);
    }

    private static String describe(Rooms rooms) {
        return rooms.all() ? "all rooms" : "the rooms " + String.join(", ", rooms.keys());
    }

    /** Removes a user and ends their logins and serial tools. */
    private CompletableFuture<ApiResponse> deleteUser(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        return users.remove(userId).thenApply(result -> switch (result) {
            case NOT_FOUND -> throw new ApiException(404, "There is no such user.");
            case LAST_ADMIN -> throw new ApiException(409, "The last admin cannot be removed.");
            case REMOVED -> {
                logins.closeUser(userId, "");
                tunnels.closeUser(userId);
                record(request, "removed user " + userId, null);
                yield ApiResponse.ok();
            }
        });
    }

    /** Changes the password of a user and ends their logins and serial tools. The login of the caller stays. */
    private CompletableFuture<ApiResponse> setPassword(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        String password = request.raw("password", UserApi.MAX_PASSWORD);
        UserApi.requireStrong(password);
        String own = request.session().tokenHash();
        return passwords.hash(password).thenCompose(hash -> users.setPassword(userId, hash, own)).thenApply(found -> {
            if (!found) throw new ApiException(404, "There is no such user.");
            logins.closeUser(userId, own);
            tunnels.closeUser(userId);
            record(request, "changed the password of " + userId, null);
            return ApiResponse.ok();
        });
    }

    /** Removes a phone with all that is stored of it, and ends its connection. */
    private CompletableFuture<ApiResponse> deleteDevice(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        return store.removeDevice(deviceId).thenApply(removed -> {
            if (!removed) throw new ApiException(404, "There is no such device.");
            devices.remove(deviceId);
            record(request, "removed device", deviceId);
            return ApiResponse.ok();
        });
    }

    /** Answers with every phone, whether it is online, and the browsers that are open on it. */
    private CompletableFuture<ApiResponse> listConnections(ApiRequest request) {
        return store.devices().thenCombine(store.rooms(), (all, rooms) -> {
            Map<String, String> names = rooms.stream().collect(Collectors.toMap(Room::roomKey, Room::name));
            CompletableFuture<ArrayNode> result = CompletableFuture.completedFuture(ApiResponse.array());
            for (Device device : all) {
                CompletableFuture<List<Browser>> browsers = devices.find(device.deviceId())
                        .map(DeviceSession::browsers).orElse(CompletableFuture.completedFuture(List.of()));
                result = result.thenCombine(browsers, (array, list) -> {
                    ObjectNode node = array.addObject().put("deviceId", device.deviceId()).put("name", device.name())
                            .put("roomName", names.get(device.roomKey())).put("online", devices.online(device.deviceId()));
                    ArrayNode peers = node.putArray("browsers");
                    for (Browser b : list) {
                        peers.addObject().put("peerId", b.peerId()).put("userId", b.userId()).put("role", b.role().json());
                    }
                    return array;
                });
            }
            return result.thenApply(ApiResponse::of);
        }).thenCompose(response -> response);
    }

    /**
     * Logs what an admin did.
     *
     * @param deviceId the phone it was about, or {@code null}
     */
    private void record(ApiRequest request, String what, String deviceId) {
        log.info("admin {} {} {}", request.session().userId(), what, deviceId == null ? "" : deviceId);
        events.add(EventLog.Level.INFO, "admin", what, deviceId, request.session().userId(), null);
    }
}
