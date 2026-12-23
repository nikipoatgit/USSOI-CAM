package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Text;
import ussoi.Version;
import ussoi.auth.Challenges;
import ussoi.auth.LoginKey;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Phone login, see proto/README.md. */
public final class DeviceLoginApi {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger("DeviceLogin");

    private static final String WRONG_ROOM = "Wrong room or room password.";

    /** Who is logging in, as far as it says so itself. */
    private record Phone(String deviceId, String name, String appVersion, String address) {}

    private record Secret(String roomId, String password, String challenge) {}

    private final DeviceStore store;
    private final Passwords passwords;
    private final EventLog events;
    private final LoginKey key = new LoginKey();
    private final Challenges challenges = new Challenges(System::currentTimeMillis);
    private final RateLimiter keyLimit = new RateLimiter(60, 60_000, System::currentTimeMillis);
    private final RateLimiter loginLimit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public DeviceLoginApi(DeviceStore store, Passwords passwords, EventLog events) {
        this.store = store;
        this.passwords = passwords;
        this.events = events;
    }

    public void register(Routes routes) {
        routes.open("/api/device/authenticate", call -> switch (call.text("type", 16)) {
            case "getKey" -> getKey(call);
            case "login" -> login(call);
            default -> throw new ApiException(400, "\"type\" must be getKey or login.");
        });
    }

    /** Whether a phone can encrypt this login. RSA has a fixed size, and the phone's JSON writer also escapes "/". */
    static boolean fits(String roomId, String password) {
        ObjectNode secret = Reply.object().put("roomId", roomId).put("roomPwd", password)
                .put("challenge", Tokens.random(Challenges.BYTES));
        String json = secret.toString().replace("/", "\\/");
        return json.getBytes(StandardCharsets.UTF_8).length <= LoginKey.MAX_BYTES;
    }

    private CompletableFuture<Reply> getKey(Call call) {
        if (!keyLimit.tryAcquire(call.client().address())) throw tooMany(call);
        return CompletableFuture.completedFuture(Reply.of(Reply.object()
                .put("publicKey", key.publicKey()).put("challenge", challenges.issue())));
    }

    private CompletableFuture<Reply> login(Call call) {
        if (call.body().path("protocolVersion").asInt() != Version.PROTOCOL) {
            throw new ApiException(426, "This server needs a USSOI app of version " + Version.SERVER
                    + ". Update the app or the server so both match.");
        }
        String deviceId = deviceId(call);
        String name = Text.clean(call.text("deviceName", 256), Call.MAX_NAME);
        String appVersion = call.text("appVersion", 32);
        String data = call.raw("data", 4096);
        String address = call.client().address();
        if (!loginLimit.tryAcquire(address)) throw tooMany(call);

        Phone phone = new Phone(deviceId, name, appVersion, address);
        return passwords.run(() -> decrypt(data)).thenCompose(secret -> {
            requireFresh(secret, phone);
            return store.room(secret.roomId)
                    .thenCompose(room -> passwords.verify(secret.password, room.map(Room::passwordHash).orElse(null)))
                    .thenCompose(correct -> {
                        if (!correct) throw refused(phone, WRONG_ROOM);
                        loginLimit.release(address);
                        return enroll(phone, secret.roomId);
                    });
        });
    }

    /** The phone may not retry a 401, but a restart or a slow login must not stop it, so these are a 5xx. */
    private void requireFresh(Secret secret, Phone phone) {
        if (secret == null) throw new ApiException(503, "The server restarted during the login. Try again.");
        if (!challenges.redeem(secret.challenge)) {
            log.warn("{}: login with a used or expired challenge from {}", phone.deviceId, phone.address);
            throw new ApiException(503, "The login expired. Try again.");
        }
    }

    private CompletableFuture<Reply> enroll(Phone phone, String roomId) {
        String token = Tokens.random(32);
        return store.enroll(phone.deviceId, roomId, phone.name, Tokens.hash(token)).thenApply(result -> switch (result) {
            case ROOM_GONE -> throw refused(phone, WRONG_ROOM);
            case IN_OTHER_ROOM -> throw refused(phone, "This phone belongs to another room. Ask an admin"
                    + " to remove the phone on the admin page, then connect again.");
            case DONE -> {
                log.info("{}: phone \"{}\" logged in to room {} from {}, app {}",
                        phone.deviceId, phone.name, roomId, phone.address, phone.appVersion);
                events.add(EventLog.Level.INFO, "device", "logged in to room " + roomId + " from " + phone.address,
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

    /** Null if the data was not made with this key, for example because the server restarted in between. */
    private Secret decrypt(String data) {
        try {
            JsonNode json = JSON.readTree(key.decrypt(data));
            return new Secret(json.path("roomId").asText(), json.path("roomPwd").asText(), json.path("challenge").asText());
        } catch (GeneralSecurityException | IOException e) {
            return null;
        }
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
