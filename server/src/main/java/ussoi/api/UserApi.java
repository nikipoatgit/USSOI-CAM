package ussoi.api;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.db.UserStore;
import ussoi.device.Devices;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Client;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.http.SessionCookie;
import ussoi.tunnel.Tunnel;
import ussoi.tunnel.Tunnels;
import ussoi.ws.OpenLogins;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Login, and what a logged-in user sees outside a device page: rooms, phones and serial tunnels. Admins also add and
 * remove rooms here.
 */
public final class UserApi {
    /** In characters, for new passwords of users and rooms. */
    static final int MIN_PASSWORD = 8;
    /** In characters. Longer fields are refused before any work is done. */
    static final int MAX_PASSWORD = 256;
    private static final Duration SESSION_LIFETIME = Duration.ofDays(7);
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final UserStore users;
    private final DeviceStore store;
    private final Devices devices;
    private final Tunnels tunnels;
    private final OpenLogins logins;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;
    private final RateLimiter loginLimit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public UserApi(UserStore users, DeviceStore store, Devices devices, Tunnels tunnels, OpenLogins logins,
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
        routes.open("/api/user/login", sealed.opened("/api/user/login", this::login));
        routes.secured("/api/user/logout", Role.VIEWER, this::logout);
        routes.secured("/api/user/me", Role.VIEWER, this::me);
        routes.secured("/api/user/devices", Role.VIEWER, this::devices);
        routes.secured("/api/user/rooms/add", Role.ADMIN, sealed.opened("/api/user/rooms/add", this::addRoom));
        routes.secured("/api/user/rooms/remove", Role.ADMIN, this::removeRoom);
        routes.secured("/api/device/tunnels", Role.OPERATOR, this::tunnels);
    }

    /**
     * Checks the password. It is also checked if there is no such user. At most 10 attempts in 5 minutes for each
     * address; a right password does not count.
     */
    private CompletableFuture<Reply> login(Call call) {
        String userId = call.text("userId", Call.MAX_NAME);
        String password = call.raw("password", MAX_PASSWORD);
        String address = call.client().address();
        if (!loginLimit.tryAcquire(address)) {
            log.warn("too many logins from {}", address);
            throw new ApiException(429, "Too many attempts. Wait 5 minutes and try again.");
        }
        return users.find(userId).thenCompose(found -> {
            UserStore.User user = found.orElse(null);
            return passwords.verify(password, user == null ? null : user.passwordHash()).thenCompose(correct -> {
                if (!correct) throw wrongLogin(userId, address);
                loginLimit.release(address);
                return openSession(user, call.client());
            });
        });
    }

    /** Stores a new session and answers with its cookie. */
    private CompletableFuture<Reply> openSession(UserStore.User user, Client client) {
        String token = Tokens.random(32);
        long expiresAt = System.currentTimeMillis() + SESSION_LIFETIME.toMillis();
        return users.addSession(user, Tokens.hash(token), expiresAt).thenApply(stored -> {
            if (!stored) throw wrongLogin(user.userId(), client.address());
            log.info("user {} logged in from {}", user.userId(), client.address());
            events.add(EventLog.Level.INFO, "login", "logged in from " + client.address(), null, user.userId(), null);
            return Reply.of(Reply.object().put("ok", true).put("role", user.role().json()).put("name", user.name()))
                    .withCookie(SessionCookie.set(token, SESSION_LIFETIME.toSeconds(), client.secure()));
        });
    }

    /**
     * Logs a failed login.
     *
     * @return the error to throw, the same for a wrong user and a wrong password
     */
    private ApiException wrongLogin(String userId, String address) {
        log.warn("failed login for \"{}\" from {}", userId, address);
        events.add(EventLog.Level.WARN, "login", "failed login from " + address, null, userId, null);
        return new ApiException(401, "Wrong user or password.");
    }

    /** Ends this login and closes its sockets. Tunnel tokens stay, so that a ground control program keeps running. */
    private CompletableFuture<Reply> logout(Call call) {
        String tokenHash = call.session().tokenHash();
        return users.removeSession(tokenHash).thenApply(done -> {
            logins.closeSession(tokenHash);
            log.info("user {} logged out", call.session().userId());
            return Reply.ok().withCookie(SessionCookie.clear(call.client().secure()));
        });
    }

    /** Answers with who is logged in. */
    private CompletableFuture<Reply> me(Call call) {
        UserStore.Session s = call.session();
        return CompletableFuture.completedFuture(Reply.of(Reply.object()
                .put("userId", s.userId()).put("name", s.name()).put("role", s.role().json())));
    }

    /**
     * Answers with the rooms the user may enter and their phones. Admins also learn which entries are old ones of a
     * phone whose app was installed again.
     */
    private CompletableFuture<Reply> devices(Call call) {
        CompletableFuture<Map<String, String>> reinstalled = call.session().role() == Role.ADMIN
                ? store.reinstalled() : CompletableFuture.completedFuture(Map.of());
        return store.roomsOf(call.session().userId()).thenCombine(store.devices(), (rooms, all) -> {
            ArrayNode result = Reply.array();
            for (Room room : rooms) {
                ObjectNode node = result.addObject().put("roomKey", room.roomKey()).put("roomId", room.roomId())
                        .put("roomName", room.name());
                ArrayNode list = node.putArray("devices");
                for (Device device : all) {
                    if (!device.roomKey().equals(room.roomKey())) continue;
                    boolean online = devices.online(device.deviceId());
                    ObjectNode entry = list.addObject().put("deviceId", device.deviceId()).put("name", device.name()).put("online", online)
                            .put("lastSeenMs", online ? System.currentTimeMillis() : device.lastSeenAt());
                    String newest = reinstalled.join().get(device.deviceId());  // asked first, so it is there
                    if (newest != null) entry.put("reinstalledAs", newest);
                }
            }
            return Reply.of(result);
        });
    }

    /** Adds a room. Its ID and name must be new. */
    private CompletableFuture<Reply> addRoom(Call call) {
        String roomId = call.text("roomId", Call.MAX_NAME);
        String name = call.text("roomName", Call.MAX_NAME);
        String password = call.raw("password", MAX_PASSWORD);
        requireStrong(password);
        return passwords.hash(password).thenCompose(hash -> store.addRoom(roomId, name, hash))
                .thenApply(added -> {
                    if (!added) throw new ApiException(409, "A room with this ID or name already exists.");
                    record(call, "added room " + roomId);
                    return Reply.ok();
                });
    }

    /** Removes a room with its phones and ends their connections. */
    private CompletableFuture<Reply> removeRoom(Call call) {
        String roomKey = call.text("roomKey", Call.MAX_NAME);
        return store.removeRoom(roomKey).thenApply(removed -> {
            List<String> ids = removed.orElseThrow(() -> new ApiException(404, "There is no such room."));
            ids.forEach(devices::remove);
            record(call, "removed room " + roomKey + " with " + ids.size() + " devices");
            return Reply.ok();
        });
    }

    /** Answers with the tunnels of a phone, who is connected, and the caller's own tokens. */
    private CompletableFuture<Reply> tunnels(Call call) {
        String deviceId = call.text("deviceId", Call.MAX_NAME);
        return store.deviceOf(call.session().userId(), deviceId).thenCompose(device -> {
            if (device.isEmpty()) throw new ApiException(404, "There is no such device.");
            return store.tunnels(deviceId, call.session().tokenHash());
        }).thenApply(rows -> {
            ArrayNode result = Reply.array();
            for (DeviceStore.TunnelAccess access : rows) {
                DeviceStore.TunnelRow row = access.tunnel();
                Tunnel.Usage usage = tunnels.usage(row);
                result.addObject().put("tunnelId", row.tunnelId()).put("name", row.name()).put("token", access.token())
                        .put("phoneConnected", usage.phoneConnected()).put("controllers", usage.controllers())
                        .put("listeners", usage.listeners());
            }
            return Reply.of(result);
        });
    }

    /** Refuses a password that is too short, with status 400. */
    static void requireStrong(String password) {
        if (password.length() < MIN_PASSWORD) {
            throw new ApiException(400, "The password needs at least " + MIN_PASSWORD + " characters.");
        }
    }

    private void record(Call call, String what) {
        log.info("user {} {}", call.session().userId(), Text.clean(what, 200));
        events.add(EventLog.Level.INFO, "rooms", what, null, call.session().userId(), null);
    }
}
