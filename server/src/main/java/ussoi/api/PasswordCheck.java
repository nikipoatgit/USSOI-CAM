package ussoi.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.Device;
import ussoi.db.EventLog;
import ussoi.db.UserStore;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;

import java.util.concurrent.CompletableFuture;

/**
 * Asks an admin for the password again before a shell or the data of a phone is opened: on plain HTTP a copied login
 * cookie would otherwise be enough. All requests share one limit of attempts.
 */
public final class PasswordCheck {
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final UserStore users;
    private final DeviceStore store;
    private final Passwords passwords;
    private final EventLog events;
    private final RateLimiter limit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public PasswordCheck(UserStore users, DeviceStore store, Passwords passwords, EventLog events) {
        this.users = users;
        this.store = store;
        this.passwords = passwords;
        this.events = events;
    }

    /**
     * Checks the password and gives the phone of the request, which has the fields deviceId and password.
     *
     * @param what the password is for, in words for the log
     * @return the phone, or a failure: 403 for a wrong password, 404 for a phone that the user may not see
     * @throws ApiException 429 after 10 wrong attempts in 5 minutes from one address
     */
    CompletableFuture<Device> verifyAndFindPhone(ApiRequest request, String what) {
        String deviceId = request.text("deviceId", ApiRequest.MAX_NAME);
        return verify(request, what, deviceId)
                .thenCompose(done -> store.deviceOf(request.session().userId(), deviceId))
                .thenApply(device -> device.orElseThrow(() -> new ApiException(404, "There is no such phone.")));
    }

    /**
     * Checks the field password, which must be that of the caller. Fails like {@link #verifyAndFindPhone}.
     *
     * @param deviceId the phone it is about, for the log, or {@code null}
     */
    CompletableFuture<Void> verify(ApiRequest request, String what, String deviceId) {
        String password = request.raw("password", UserApi.MAX_PASSWORD);
        String userId = request.session().userId();
        String address = request.client().address();
        if (!limit.tryAcquire(address)) throw new ApiException(429, "Too many attempts. Wait 5 minutes and try again.");
        return users.find(userId)
                .thenCompose(user -> passwords.verify(password, user.map(UserStore.User::passwordHash).orElse(null)))
                .thenAccept(correct -> {
                    if (!correct) {
                        log.warn("wrong password for {} from user {} at {}", what, userId, address);
                        events.add(EventLog.Level.WARN, "admin", "wrong password for " + what, deviceId, userId, null);
                        throw new ApiException(403, "Wrong password.");
                    }
                    limit.release(address);
                });
    }
}
