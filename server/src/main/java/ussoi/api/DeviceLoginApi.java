package ussoi.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;
import ussoi.Version;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Room;
import ussoi.db.EventLog;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Phone login, see proto/README.md. */
public final class DeviceLoginApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.DeviceLogin");

    private static final String PATH = "/api/device/authenticate";
    private static final String WRONG_ROOM = "Wrong room or room password.";

    /** Who is logging in, as far as it says so itself. */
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

    public void register(Routes routes) {
        Routes.Handler login = sealed.opened(PATH, this::login);
        routes.open(PATH, call -> {
            requireVersion(call);
            return login.handle(call);
        });
    }

    private static void requireVersion(Call call) {
        if (call.body().path("protocolVersion").asInt() != Version.PROTOCOL) {
            throw new ApiException(426, "This server needs a USSOI app of version " + Version.SERVER
                    + ". Update the app or the server so both match.");
        }
    }

    private CompletableFuture<Reply> login(Call call) {
        String address = call.client().address();
        Phone phone = new Phone(deviceId(call), Text.clean(call.text("deviceName", 256), Call.MAX_NAME),
                call.text("appVersion", 32), call.body().has("androidId") ? call.text("androidId", 64) : null, address);
        String roomId = call.raw("roomId", 256);
        String password = call.raw("roomPwd", UserApi.MAX_PASSWORD);
        if (!loginLimit.tryAcquire(address)) throw tooMany(call);
        return store.room(roomId)
                .thenCompose(room -> passwords.verify(password, room.map(Room::passwordHash).orElse(null)).thenCompose(correct -> {
                    if (!correct) throw refused(phone, WRONG_ROOM);
                    loginLimit.release(address);
                    return enroll(phone, room.orElseThrow());
                }));
    }

    private CompletableFuture<Reply> enroll(Phone phone, Room room) {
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
                yield Reply.of(Reply.object().put("deviceToken", token).put("deviceId", phone.deviceId));
            }
        });
    }

    private static String deviceId(Call call) {
        String text = call.text("deviceId", 36);
        try {
            if (UUID.fromString(text).toString().equalsIgnoreCase(text)) return text;
        } catch (IllegalArgumentException ignored) {
            // reported below
        }
        throw new ApiException(400, "\"deviceId\" must be a UUID.");
    }

    private ApiException refused(Phone phone, String message) {
        log.warn("{}: login refused from {}: {}", phone.deviceId, phone.address, message);
        events.add(EventLog.Level.WARN, "device", "login refused from " + phone.address + ": " + message,
                phone.deviceId, null, null);
        return new ApiException(401, message);
    }

    private ApiException tooMany(Call call) {
        log.warn("too many phone logins from {}", call.client().address());
        return new ApiException(429, "Too many attempts. The phone tries again later.");
    }
}
