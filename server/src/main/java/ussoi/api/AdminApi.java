package ussoi.api;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Passwords;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.EventLog;
import ussoi.db.UserStore;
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

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Users, devices and live connections, for admins only. */
public final class AdminApi {
    private static final Logger log = LoggerFactory.getLogger("Api");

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

    public void register(Routes routes) {
        routes.secured("/api/admin/users", Role.ADMIN, this::listUsers);
        routes.secured("/api/admin/users/add", Role.ADMIN, sealed.opened("/api/admin/users/add", this::addUser));
        routes.secured("/api/admin/users/remove", Role.ADMIN, this::removeUser);
        routes.secured("/api/admin/users/password", Role.ADMIN, sealed.opened("/api/admin/users/password", this::setPassword));
        routes.secured("/api/admin/devices/remove", Role.ADMIN, this::removeDevice);
        routes.secured("/api/admin/connections", Role.ADMIN, this::connections);
    }

    private CompletableFuture<Reply> listUsers(Call call) {
        return users.list().thenApply(all -> {
            ArrayNode result = Reply.array();
            for (User u : all) {
                result.addObject().put("userId", u.userId()).put("name", u.name())
                        .put("role", u.role().json()).put("createdAt", u.createdAt());
            }
            return Reply.of(result);
        });
    }

    private CompletableFuture<Reply> addUser(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        String name = call.text("name", Call.MAX_NAME);
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        Role role = Role.parse(call.text("role", 16))
                .orElseThrow(() -> new ApiException(400, "The role must be admin, operator or viewer."));
        UserApi.requireStrong(password);
        return passwords.hash(password)
                .thenCompose(hash -> users.add(new User(userId, name, role, System.currentTimeMillis(), hash)))
                .thenApply(added -> {
                    if (!added) throw new ApiException(409, "A user with this id already exists.");
                    record(call, "added user " + userId + " as " + role.json(), null);
                    return Reply.ok();
                });
    }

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

    private CompletableFuture<Reply> removeDevice(Call call) {
        String deviceId = call.text("deviceId", Call.MAX_NAME);
        return store.removeDevice(deviceId).thenApply(removed -> {
            if (!removed) throw new ApiException(404, "There is no such device.");
            devices.remove(deviceId);
            record(call, "removed device", deviceId);
            return Reply.ok();
        });
    }

    private CompletableFuture<Reply> connections(Call call) {
        return store.devices().thenCompose(all -> {
            CompletableFuture<ArrayNode> result = CompletableFuture.completedFuture(Reply.array());
            for (Device device : all) {
                CompletableFuture<List<Browser>> browsers = devices.find(device.deviceId())
                        .map(DeviceSession::browsers).orElse(CompletableFuture.completedFuture(List.of()));
                result = result.thenCombine(browsers, (array, list) -> {
                    ObjectNode node = array.addObject().put("deviceId", device.deviceId()).put("name", device.name())
                            .put("roomId", device.roomId()).put("online", devices.online(device.deviceId()));
                    ArrayNode peers = node.putArray("browsers");
                    for (Browser b : list) {
                        peers.addObject().put("peerId", b.peerId()).put("userId", b.userId()).put("role", b.role().json());
                    }
                    return array;
                });
            }
            return result.thenApply(Reply::of);
        });
    }

    private void record(Call call, String what, String deviceId) {
        log.info("admin {} {} {}", call.session().userId(), what, deviceId == null ? "" : deviceId);
        events.add(EventLog.Level.INFO, "admin", what, deviceId, call.session().userId(), null);
    }
}
