package ussoi.api;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.auth.Totp;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.db.TwoStepStore;
import ussoi.db.UserStore;
import ussoi.device.DeviceRegistry;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.ClientInfo;
import ussoi.http.Routes;
import ussoi.http.SessionCookie;
import ussoi.tunnel.Tunnel;
import ussoi.tunnel.ToolPorts;
import ussoi.tunnel.TunnelRegistry;
import ussoi.ws.LoginSocketRegistry;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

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
    private final DeviceRegistry devices;
    private final TunnelRegistry tunnels;
    private final ToolPorts toolPorts;
    private final LoginSocketRegistry logins;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;
    private final TwoStepStore twoStep;
    private final RateLimiter loginLimit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);
    private final RateLimiter codeLimit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public UserApi(UserStore users, DeviceStore store, DeviceRegistry devices, TunnelRegistry tunnels,
                   ToolPorts toolPorts, LoginSocketRegistry logins, Passwords passwords, EventLog events, SealedRequests sealed,
                   TwoStepStore twoStep) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.tunnels = tunnels;
        this.toolPorts = toolPorts;
        this.logins = logins;
        this.passwords = passwords;
        this.events = events;
        this.sealed = sealed;
        this.twoStep = twoStep;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.open("/api/auth/login", sealed.opened("/api/auth/login", this::login));
        routes.secured("/api/auth/logout", Role.VIEWER, this::logout);
        routes.secured("/api/auth/me", Role.VIEWER, this::me);
        routes.secured("/api/rooms/list", Role.VIEWER, this::listRooms);
        routes.secured("/api/rooms/create", Role.ADMIN, sealed.opened("/api/rooms/create", this::createRoom));
        routes.secured("/api/rooms/delete", Role.ADMIN, this::deleteRoom);
        routes.secured("/api/tunnels/list", Role.OPERATOR, this::listTunnels);
        routes.secured("/api/tunnels/set-port", Role.ADMIN, this::setPort);
    }

    /**
     * Checks the password. It is also checked if there is no such user. At most 10 attempts in 5 minutes for each
     * address; a right password does not count.
     */
    private CompletableFuture<ApiResponse> login(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        String password = request.raw("password", MAX_PASSWORD);
        String address = request.client().address();
        if (!loginLimit.tryAcquire(address)) {
            log.warn("too many logins from {}", address);
            throw new ApiException(429, "Too many attempts. Wait 5 minutes and try again.");
        }
        return users.find(userId).thenCompose(found -> {
            UserStore.User user = found.orElse(null);
            return passwords.verify(password, user == null ? null : user.passwordHash()).thenCompose(correct -> {
                if (!correct) throw wrongLogin(userId, address);
                return twoStep.secret(user.userId()).thenCompose(secret -> secret.isEmpty()
                        ? welcome(user, request.client()) : checkCode(user, secret.get(), request));
            });
        });
    }

    private CompletableFuture<ApiResponse> welcome(UserStore.User user, ClientInfo client) {
        loginLimit.release(client.address());
        return openSession(user, client);
    }

    /**
     * The second step. Without a code the answer is {@code needsCode}, so that the page asks for it and sends everything
     * again. At most 10 wrong codes in 5 minutes for each user, from wherever they come.
     */
    private CompletableFuture<ApiResponse> checkCode(UserStore.User user, byte[] secret, ApiRequest request) {
        String address = request.client().address();
        String code = request.body().path("code").asText("").replace(" ", "");
        if (code.isEmpty()) {
            loginLimit.release(address);
            return CompletableFuture.completedFuture(ApiResponse.of(ApiResponse.object().put("needsCode", true)));
        }
        String account = Tokens.hash(user.userId());  // the limiter would take an id with a colon for an address
        if (!codeLimit.tryAcquire(account)) {
            throw new ApiException(429, "Too many attempts. Wait 5 minutes and try again.");
        }
        OptionalLong step = Totp.verify(secret, code, System.currentTimeMillis());
        CompletableFuture<Boolean> fresh = step.isEmpty() ? CompletableFuture.completedFuture(false)
                : twoStep.use(user.userId(), step.getAsLong());
        return fresh.thenCompose(right -> {
            if (!right) {
                log.warn("wrong code for \"{}\" from {}", user.userId(), address);
                events.add(EventLog.Level.WARN, "login", "wrong two-step code from " + address, null, user.userId(), null);
                throw new ApiException(401, "Wrong or used code. Enter the one that the app shows now.");
            }
            codeLimit.release(account);
            return welcome(user, request.client());
        });
    }

    /** Stores a new session and answers with its cookie. */
    private CompletableFuture<ApiResponse> openSession(UserStore.User user, ClientInfo client) {
        String token = Tokens.random(32);
        long expiresAt = System.currentTimeMillis() + SESSION_LIFETIME.toMillis();
        return users.addSession(user, Tokens.hash(token), expiresAt).thenApply(stored -> {
            if (!stored) throw wrongLogin(user.userId(), client.address());
            log.info("user {} logged in from {}", user.userId(), client.address());
            events.add(EventLog.Level.INFO, "login", "logged in from " + client.address(), null, user.userId(), null);
            return ApiResponse.of(ApiResponse.object().put("ok", true).put("role", user.role().json())
                    .put("name", user.name()))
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
    private CompletableFuture<ApiResponse> logout(ApiRequest request) {
        String tokenHash = request.session().tokenHash();
        return users.removeSession(tokenHash).thenApply(done -> {
            logins.closeSession(tokenHash);
            log.info("user {} logged out", request.session().userId());
            events.add(EventLog.Level.INFO, "login", "logged out", null, request.session().userId(), null);
            return ApiResponse.ok().withCookie(SessionCookie.clear(request.client().secure()));
        });
    }

    /** Answers with who is logged in. */
    private CompletableFuture<ApiResponse> me(ApiRequest request) {
        UserStore.Session s = request.session();
        return CompletableFuture.completedFuture(ApiResponse.of(ApiResponse.object()
                .put("userId", s.userId()).put("name", s.name()).put("role", s.role().json())));
    }

    /**
     * Answers with the rooms the user may enter and their phones. Admins also learn which entries are old ones of a
     * phone whose app was installed again.
     */
    private CompletableFuture<ApiResponse> listRooms(ApiRequest request) {
        CompletableFuture<Map<String, String>> replacedDevices = request.session().role() == Role.ADMIN
                ? store.replacedDevices() : CompletableFuture.completedFuture(Map.of());
        return store.roomsOf(request.session().userId()).thenCombine(store.devices(), (rooms, all) -> {
            ArrayNode result = ApiResponse.array();
            for (Room room : rooms) {
                ObjectNode node = result.addObject().put("roomKey", room.roomKey()).put("roomId", room.roomId())
                        .put("roomName", room.name());
                ArrayNode list = node.putArray("devices");
                for (Device device : all) {
                    if (!device.roomKey().equals(room.roomKey())) continue;
                    boolean online = devices.online(device.deviceId());
                    ObjectNode entry = list.addObject().put("deviceId", device.deviceId()).put("name", device.name()).put("online", online)
                            .put("lastSeenAt", online ? System.currentTimeMillis() : device.lastSeenAt());
                    String newest = replacedDevices.join().get(device.deviceId());  // asked first, so it is there
                    if (newest != null) entry.put("replacedByDeviceId", newest);
                }
            }
            return ApiResponse.of(result);
        });
    }

    /** Adds a room. Its ID and name must be new. */
    private CompletableFuture<ApiResponse> createRoom(ApiRequest request) {
        String roomId = request.text("roomId", ApiRequest.MAX_NAME);
        String name = request.text("roomName", ApiRequest.MAX_NAME);
        String password = request.raw("password", MAX_PASSWORD);
        requireStrong(password);
        return passwords.hash(password).thenCompose(hash -> store.addRoom(roomId, name, hash))
                .thenApply(added -> {
                    if (!added) throw new ApiException(409, "A room with this ID or name already exists.");
                    record(request, "added room " + roomId);
                    return ApiResponse.ok();
                });
    }

    /** Removes a room with its phones and ends their connections. */
    private CompletableFuture<ApiResponse> deleteRoom(ApiRequest request) {
        String roomKey = request.text("roomKey", ApiRequest.MAX_NAME);
        return store.removeRoom(roomKey).thenApply(removed -> {
            List<String> ids = removed.orElseThrow(() -> new ApiException(404, "There is no such room."));
            ids.forEach(devices::remove);
            record(request, "removed room " + roomKey + " with " + ids.size() + " devices");
            return ApiResponse.ok();
        });
    }

    /** Answers with the tunnels of a phone, who is connected, and the caller's own tokens. */
    private CompletableFuture<ApiResponse> listTunnels(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        return store.deviceOf(request.session().userId(), deviceId).thenCompose(device -> {
            if (device.isEmpty()) throw new ApiException(404, "There is no such device.");
            return store.tunnels(deviceId, request.session().tokenHash());
        }).thenApply(rows -> {
            ArrayNode result = ApiResponse.array();
            for (DeviceStore.TunnelAccess access : rows) {
                DeviceStore.TunnelRow row = access.tunnel();
                Tunnel.Usage usage = tunnels.usage(row);
                ToolPorts.State port = toolPorts.state(row);
                result.addObject().put("tunnelId", row.tunnelId()).put("name", row.name()).put("token", access.token())
                        .put("phoneConnected", usage.phoneConnected()).put("controllers", usage.controllers())
                        .put("listeners", usage.listeners()).put("portOpenTo", port.openTo().word())
                        .put("port", port.number()).put("portError", port.error());
            }
            return ApiResponse.of(result);
        });
    }

    /** Opens or closes the TCP and UDP port of a tunnel. The server chooses the number. */
    private CompletableFuture<ApiResponse> setPort(ApiRequest request) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        String tunnelId = request.text("tunnelId", ApiRequest.MAX_NAME);
        ToolPorts.OpenTo openTo = ToolPorts.OpenTo.parse(request.text("openTo", 16))
                .orElseThrow(() -> new ApiException(400, "A port can be open to off, server or network."));
        return store.tunnels(deviceId, request.session().tokenHash()).thenCompose(rows -> {
            DeviceStore.TunnelRow row = rows.stream().map(DeviceStore.TunnelAccess::tunnel)
                    .filter(t -> t.tunnelId().equals(tunnelId)).findFirst()
                    .orElseThrow(() -> new ApiException(404, "There is no such tunnel."));
            return toolPorts.set(row, openTo);
        }).handle((state, e) -> {
            if (e != null) {
                Throwable cause = e instanceof CompletionException ? e.getCause() : e;
                if (cause instanceof ToolPorts.PortException) throw new ApiException(409, cause.getMessage());
                throw e instanceof CompletionException c ? c : new CompletionException(e);
            }
            String what = "set the port of tunnel " + tunnelId + " to " + openTo.word();
            log.info("user {} {} on {}", request.session().userId(), what, deviceId);
            events.add(EventLog.Level.INFO, "tunnels", what, deviceId, request.session().userId(), null);
            return ApiResponse.of(ApiResponse.object().put("portOpenTo", state.openTo().word()).put("port", state.number()));
        });
    }

    /** Refuses a password that is too short, with status 400. */
    static void requireStrong(String password) {
        if (password.length() < MIN_PASSWORD) {
            throw new ApiException(400, "The password needs at least " + MIN_PASSWORD + " characters.");
        }
    }

    private void record(ApiRequest request, String what) {
        log.info("user {} {}", request.session().userId(), TextUtils.clean(what, 200));
        events.add(EventLog.Level.INFO, "rooms", what, null, request.session().userId(), null);
    }
}
