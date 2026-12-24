package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Passwords;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.db.UserStore;
import ussoi.db.UserStore.Rooms;
import ussoi.db.UserStore.User;
import ussoi.device.Browser;
import ussoi.device.DeviceSession;
import ussoi.device.Devices;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.tunnel.Tunnels;
import ussoi.ws.OpenLogins;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Users, devices and live connections, for admins only. A change counts at once: it also ends the open connections that
 * are no longer allowed.
 */
public final class AdminApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final UserStore users;
    private final DeviceStore store;
    private final Devices devices;
    private final Tunnels tunnels;
    private final OpenLogins logins;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;

    public AdminApi(UserStore users, DeviceStore store, Devices devices, Tunnels tunnels, OpenLogins logins,
                    Passwords passwords, EventLog events, SealedRequests sealed) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.tunnels = tunnels;
        this.logins = logins;
        this.passwords = passwords;
        this.events = events;
        this.sealed = sealed;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/users", Role.ADMIN, this::listUsers);
        routes.secured("/api/admin/users/add", Role.ADMIN, sealed.opened("/api/admin/users/add", this::addUser));
        routes.secured("/api/admin/users/remove", Role.ADMIN, this::removeUser);
        routes.secured("/api/admin/users/password", Role.ADMIN, sealed.opened("/api/admin/users/password", this::setPassword));
        routes.secured("/api/admin/users/rooms", Role.ADMIN, this::setRooms);
        routes.secured("/api/admin/devices/remove", Role.ADMIN, this::removeDevice);
        routes.secured("/api/admin/connections", Role.ADMIN, this::connections);
    }

    /** Answers with all users and the rooms they may enter. */
    private CompletableFuture<Reply> listUsers(Call call) {
        return users.list().thenCombine(users.selectedRooms(), (all, selected) -> {
            ArrayNode result = Reply.array();
            for (User u : all) {
                List<String> rooms = u.role() == Role.ADMIN ? null : selected.get(u.userId());
                ObjectNode node = result.addObject().put("userId", u.userId()).put("name", u.name())
                        .put("role", u.role().json()).put("createdAt", u.createdAt()).put("allRooms", rooms == null);
                ArrayNode keys = node.putArray("roomKeys");
                if (rooms != null) rooms.forEach(keys::add);
            }
            return Reply.of(result);
        });
    }

    /** Adds a user. An admin always gets all rooms, for others the call must name them. */
    private CompletableFuture<Reply> addUser(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        String name = call.text("name", Call.MAX_NAME);
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        Role role = Role.parse(call.text("role", 16))
                .orElseThrow(() -> new ApiException(400, "The role must be admin, operator or viewer."));
        Rooms rooms = role == Role.ADMIN ? Rooms.ALL : rooms(call);
        UserApi.requireStrong(password);
        return passwords.hash(password)
                .thenCompose(hash -> users.add(new User(userId, name, role, System.currentTimeMillis(), hash), rooms))
                .thenApply(added -> {
                    if (!added) throw new ApiException(409, "A user with this id already exists.");
                    record(call, "added user " + userId + " as " + role.json() + " for " + describe(rooms), null);
                    return Reply.ok();
                });
    }

    /** Changes the rooms of a user. The user's pages connect again and open serial tools end. */
    private CompletableFuture<Reply> setRooms(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        Rooms rooms = rooms(call);
        return users.setRooms(userId, rooms).thenApply(found -> {
            if (!found) throw new ApiException(404, "There is no such user.");
            logins.recheckUser(userId);
            tunnels.closeUser(userId);
            record(call, "gave user " + userId + " " + describe(rooms), null);
            return Reply.ok();
        });
    }

    /** Reads the rooms from the call. They must be said, so that nobody gets all rooms by a forgotten field. */
    private static Rooms rooms(Call call) {
        JsonNode all = call.body().path("allRooms");
        JsonNode keys = call.body().path("roomKeys");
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
    private CompletableFuture<Reply> removeUser(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        return users.remove(userId).thenApply(result -> switch (result) {
            case NOT_FOUND -> throw new ApiException(404, "There is no such user.");
            case LAST_ADMIN -> throw new ApiException(409, "The last admin cannot be removed.");
            case REMOVED -> {
                logins.closeUser(userId, "");
                tunnels.closeUser(userId);
                record(call, "removed user " + userId, null);
                yield Reply.ok();
            }
        });
    }

    /** Changes the password of a user and ends their logins and serial tools. The login of the caller stays. */
    private CompletableFuture<Reply> setPassword(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        UserApi.requireStrong(password);
        String own = call.session().tokenHash();
        return passwords.hash(password).thenCompose(hash -> users.setPassword(userId, hash, own)).thenApply(found -> {
            if (!found) throw new ApiException(404, "There is no such user.");
            logins.closeUser(userId, own);
            tunnels.closeUser(userId);
            record(call, "changed the password of " + userId, null);
            return Reply.ok();
        });
    }

    /** Removes a phone with all that is stored of it, and ends its connection. */
    private CompletableFuture<Reply> removeDevice(Call call) {
        String deviceId = call.text("deviceId", Call.MAX_NAME);
        return store.removeDevice(deviceId).thenApply(removed -> {
            if (!removed) throw new ApiException(404, "There is no such device.");
            devices.remove(deviceId);
            record(call, "removed device", deviceId);
            return Reply.ok();
        });
    }

    /** Answers with every phone, whether it is online, and the browsers that are open on it. */
    private CompletableFuture<Reply> connections(Call call) {
        return store.devices().thenCombine(store.rooms(), (all, rooms) -> {
            Map<String, String> names = rooms.stream().collect(Collectors.toMap(Room::roomKey, Room::name));
            CompletableFuture<ArrayNode> result = CompletableFuture.completedFuture(Reply.array());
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
            return result.thenApply(Reply::of);
        }).thenCompose(reply -> reply);
    }

    /**
     * Logs what an admin did.
     *
     * @param deviceId the phone it was about, or {@code null}
     */
    private void record(Call call, String what, String deviceId) {
        log.info("admin {} {} {}", call.session().userId(), what, deviceId == null ? "" : deviceId);
        events.add(EventLog.Level.INFO, "admin", what, deviceId, call.session().userId(), null);
    }
}
