package ussoi.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Role;
import ussoi.auth.Totp;
import ussoi.db.EventLog;
import ussoi.db.TwoStepStore;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.ws.LoginSocketRegistry;

import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;

/**
 * Two-step login: admins switch it on for themselves, and off for anyone who lost their authenticator app. Both need the
 * password of the caller. {@link UserApi} asks for the code at the login.
 */
public final class TwoStepApi {
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final TwoStepStore store;
    private final PasswordCheck check;
    private final LoginSocketRegistry logins;
    private final EventLog events;
    private final SealedRequests sealed;

    public TwoStepApi(TwoStepStore store, PasswordCheck check, LoginSocketRegistry logins, EventLog events,
                      SealedRequests sealed) {
        this.store = store;
        this.check = check;
        this.logins = logins;
        this.events = events;
        this.sealed = sealed;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/two-step/enable", Role.ADMIN, sealed.opened("/api/admin/two-step/enable", this::enable));
        routes.secured("/api/admin/two-step/disable", Role.ADMIN, sealed.opened("/api/admin/two-step/disable", this::disable));
    }

    /** The browser made the secret. A code proves that the authenticator app has it, before the login depends on it. */
    private CompletableFuture<ApiResponse> enable(ApiRequest request) {
        byte[] secret;
        try {
            secret = Totp.decode(request.text("secret", 2 * Totp.MAX_SECRET));
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "The secret is not valid. Start again.");
        }
        String code = request.text("code", 16).replace(" ", "");
        String userId = request.session().userId();
        String own = request.session().tokenHash();
        return check.verify(request, "two-step login", null).thenCompose(done -> store.secret(userId)).thenCompose(old -> {
            if (old.isPresent()) throw new ApiException(409, "Two-step login is already on.");
            OptionalLong step = Totp.verify(secret, code, System.currentTimeMillis());
            if (step.isEmpty()) {
                throw new ApiException(400, "Wrong code. Check that the clocks of the phone and the server are right.");
            }
            return store.enable(userId, secret, step.getAsLong(), own);
        }).thenApply(done -> {
            logins.closeUser(userId, own);
            record(request, "switched two-step login on");
            return ApiResponse.ok();
        });
    }

    private CompletableFuture<ApiResponse> disable(ApiRequest request) {
        String userId = request.text("userId", ApiRequest.MAX_NAME);
        return check.verify(request, "two-step login", null).thenCompose(done -> store.disable(userId)).thenApply(changed -> {
            if (!changed) throw new ApiException(404, "Two-step login is not on for this user.");
            record(request, "switched two-step login off for " + userId);
            return ApiResponse.ok();
        });
    }

    private void record(ApiRequest request, String what) {
        log.info("admin {} {}", request.session().userId(), what);
        events.add(EventLog.Level.INFO, "admin", what, null, request.session().userId(), null);
    }
}
