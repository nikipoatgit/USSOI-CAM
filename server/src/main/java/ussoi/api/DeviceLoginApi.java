package ussoi.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.TextUtils;
import ussoi.Version;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Phone login, see proto/README.md. A phone gives the ID and password of its room and gets a token for its sockets.
 * Attempts are limited to 10 in 5 minutes for each address; a right password does not count.
 */
public final class DeviceLoginApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.DeviceLogin");

    private static final String PATH = "/api/auth/device";
    /** The same text for a wrong room and a wrong password, so that nobody learns which rooms exist. */
    private static final String WRONG_ROOM = "Wrong room or room password.";

    /** Who is logging in, as far as it says so itself. androidId is {@code null} if the phone did not send it. */
    private record Phone(String deviceId, String name, String appVersion, String androidId, String address) {}

    private final DeviceStore store;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;
    private final RateLimiter loginLimit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public DeviceLoginApi(DeviceStore store, Passwords passwords, EventLog events, SealedRequests sealed) {
        this.store = store;
        this.passwords = passwords;
        this.events = events;
        this.sealed = sealed;
    }

    /**
     * Adds the login path to the table. The version is checked before decryption, so that an app that does not match
     * gets a clear answer. Called once at the start.
     */
    public void register(Routes routes) {
        Routes.Handler login = sealed.opened(PATH, this::login);
        routes.open(PATH, request -> {
            requireVersion(request);
            return login.handle(request);
        });
    }

    /** Refuses an app with another protocol version, with status 426. */
    private static void requireVersion(ApiRequest request) {
        if (request.body().path("protocolVersion").asInt() != Version.PROTOCOL) {
            throw new ApiException(426, "This server needs a USSOI app of version " + Version.SERVER
                    + ". Update the app or the server so both match.");
        }
    }

    /** Checks the room password. It is also checked if the room does not exist. */
    private CompletableFuture<ApiResponse> login(ApiRequest request) {
        String address = request.client().address();
        Phone phone = new Phone(deviceId(request),
                TextUtils.clean(request.text("deviceName", 256), ApiRequest.MAX_NAME), request.text("appVersion", 32),
                request.body().has("androidId") ? request.text("androidId", 64) : null, address);
        String roomId = request.raw("roomId", 256);
        String password = request.raw("roomPassword", UserApi.MAX_PASSWORD);
        if (!loginLimit.tryAcquire(address)) throw tooMany(request);
        return store.room(roomId)
                .thenCompose(room -> passwords.verify(password, room.map(Room::passwordHash).orElse(null)).thenCompose(correct -> {
                    if (!correct) throw refused(phone, WRONG_ROOM);
                    loginLimit.release(address);
                    return enroll(phone, room.orElseThrow());
                }));
    }

    /** Stores the phone and answers with a new token. The old token stops working. */
    private CompletableFuture<ApiResponse> enroll(Phone phone, Room room) {
        String token = Tokens.random(32);
        return store.enroll(phone.deviceId, room.roomKey(), phone.name, Tokens.hash(token), phone.androidId).thenApply(result -> switch (result) {
            case ROOM_GONE -> throw refused(phone, WRONG_ROOM);
            case IN_OTHER_ROOM -> throw refused(phone, "This phone belongs to another room. Ask an admin"
                    + " to remove the phone on the admin page, then connect again.");
            case DONE -> {
                log.info("{}: phone \"{}\" logged in to room {} from {}, app {}",
                        phone.deviceId, phone.name, room.roomId(), phone.address, phone.appVersion);
                events.add(EventLog.Level.INFO, "device", "logged in to room " + room.roomId() + " from " + phone.address,
                        phone.deviceId, null, null);
                yield ApiResponse.of(ApiResponse.object().put("deviceToken", token).put("deviceId", phone.deviceId));
            }
        });
    }

    /** Reads the id of the phone, which must be a complete UUID. */
    private static String deviceId(ApiRequest request) {
        String text = request.text("deviceId", 36);
        try {
            if (UUID.fromString(text).toString().equalsIgnoreCase(text)) return text;
        } catch (IllegalArgumentException ignored) {
            // reported below
        }
        throw new ApiException(400, "\"deviceId\" must be a UUID.");
    }

    /**
     * Logs a refused login.
     *
     * @return the error to throw, with status 401
     */
    private ApiException refused(Phone phone, String message) {
        log.warn("{}: login refused from {}: {}", phone.deviceId, phone.address, message);
        events.add(EventLog.Level.WARN, "device", "login refused from " + phone.address + ": " + message,
                phone.deviceId, null, null);
        return new ApiException(401, message);
    }

    private ApiException tooMany(ApiRequest request) {
        log.warn("too many phone logins from {}", request.client().address());
        return new ApiException(429, "Too many attempts. The phone tries again later.");
    }
}
