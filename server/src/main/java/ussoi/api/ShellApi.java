package ussoi.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.UserStore;
import ussoi.device.Devices;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.shell.Shells;

import java.util.concurrent.CompletableFuture;

/**
 * Opens a remote shell on a phone. The admin's password is asked again: on plain HTTP a copied login cookie would
 * otherwise be enough to run commands on a phone.
 */
public final class ShellApi {
    private static final String OPEN = "/api/admin/shell/open";
    private static final Logger log = LoggerFactory.getLogger("Api");

    private final UserStore users;
    private final DeviceStore store;
    private final Devices devices;
    private final Shells shells;
    private final Passwords passwords;
    private final EventLog events;
    private final SealedRequests sealed;
    private final RateLimiter limit = new RateLimiter(10, 5 * 60_000, System::currentTimeMillis);

    public ShellApi(UserStore users, DeviceStore store, Devices devices, Shells shells, Passwords passwords,
                    EventLog events, SealedRequests sealed) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.shells = shells;
        this.passwords = passwords;
        this.events = events;
        this.sealed = sealed;
    }

    public void register(Routes routes) {
        routes.secured(OPEN, Role.ADMIN, sealed.opened(OPEN, this::open));
    }

    private CompletableFuture<Reply> open(Call call) {
        String deviceId = call.text("deviceId", Call.MAX_NAME);
        String password = call.raw("password", UserApi.MAX_PASSWORD);
        String userId = call.session().userId();
        String address = call.client().address();
        if (!limit.tryAcquire(address)) throw new ApiException(429, "Too many attempts. Wait 5 minutes and try again.");
        return users.find(userId)
                .thenCompose(user -> passwords.verify(password, user.map(UserStore.User::passwordHash).orElse(null)))
                .thenCompose(correct -> {
                    if (!correct) {
                        log.warn("wrong password for a shell from user {} at {}", userId, address);
                        events.add(EventLog.Level.WARN, "admin", "wrong password for a shell", deviceId, userId, null);
                        throw new ApiException(403, "Wrong password.");
                    }
                    limit.release(address);
                    return store.deviceOf(userId, deviceId);
                })
                .thenCompose(device -> {
                    if (device.isEmpty()) throw new ApiException(404, "There is no such phone.");
                    String shellId = Shells.newId();
                    return devices.session(device.get()).openShell(userId, shellId,
                            () -> shells.open(shellId, deviceId, call.session())).thenApply(problem -> {
                        if (problem.isPresent()) {
                            shells.cancel(shellId);
                            throw new ApiException(409, problem.get());
                        }
                        return Reply.of(Reply.object().put("shellId", shellId));
                    });
                });
    }
}
