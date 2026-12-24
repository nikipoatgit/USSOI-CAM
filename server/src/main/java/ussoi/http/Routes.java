package ussoi.http;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.db.UserStore;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;

/**
 * The POST /api table. Checks the session and role before a handler runs, and turns failures into errors. The classes
 * in {@code ussoi.api} add their paths while the server starts. After that the table only gets read, from all event
 * loops.
 */
public final class Routes {
    /**
     * Answers one API path. It runs on an event loop or on the thread that found the login, so it must not block. It
     * may throw or fail the future with an {@link ApiException} to answer with an error.
     */
    @FunctionalInterface
    public interface Handler {
        CompletableFuture<ApiResponse> handle(ApiRequest request);
    }

    /** {@code needs} is null on a public route. */
    private record Route(Role needs, Handler handler) {}

    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final Map<String, Route> routes = new HashMap<>();
    private final UserStore users;

    public Routes(UserStore users) {
        this.users = users;
    }

    /** Adds a path that needs no login. {@link ApiRequest#session} is null there. */
    public void open(String path, Handler handler) {
        routes.put(path, new Route(null, handler));
    }

    /** Adds a path for logins with at least the given role. */
    public void secured(String path, Role needs, Handler handler) {
        routes.put(path, new Route(needs, handler));
    }

    /**
     * Runs the handler of a path.
     *
     * @param path without the query
     * @param body JSON, may be blank
     * @param sessionToken from the cookie, empty without a login
     * @return never fails: every problem is a {@link ApiResponse} with an error
     */
    CompletableFuture<ApiResponse> dispatch(String path, String body, String sessionToken, ClientInfo client) {
        Route route = routes.get(path);
        if (route == null) return CompletableFuture.completedFuture(ApiResponse.error(404, "There is no such API."));
        CompletableFuture<ApiResponse> result;
        try {
            JsonNode json = parse(body);
            result = route.needs == null
                    ? route.handler.handle(new ApiRequest(json, null, client))
                    : authorize(route.needs, sessionToken)
                            .thenCompose(session -> route.handler.handle(new ApiRequest(json, session, client)));
        } catch (RuntimeException e) {
            result = CompletableFuture.failedFuture(e);
        }
        return result.exceptionally(e -> failure(path, e));
    }

    /**
     * Finds the login of a token. Fails with an {@link ApiException}: 401 without a valid login, 403 if its role is too
     * low.
     */
    CompletableFuture<UserStore.Session> authorize(Role needs, String token) {
        return users.findSession(Tokens.hash(token)).thenApply(found -> {
            UserStore.Session session = found.orElseThrow(() -> new ApiException(401, "Please log in."));
            if (!session.role().atLeast(needs)) {
                throw new ApiException(403, "This needs the " + needs.json() + " role.");
            }
            return session;
        });
    }

    private static JsonNode parse(String body) {
        if (body.isBlank()) return ApiResponse.object();
        try {
            return ApiResponse.JSON.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ApiException(400, "The request is not valid JSON.");
        }
    }

    /**
     * The error answer for a failure. The user sees the text of an {@link ApiException}, and a 503 when a queue is
     * full. Everything else is logged and answered with a plain 500.
     *
     * @param path only for the log
     */
    static ApiResponse failure(String path, Throwable e) {
        Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        if (cause instanceof ApiException api) return ApiResponse.error(api.status(), api.getMessage());
        if (cause instanceof RejectedExecutionException) {
            return ApiResponse.error(503, "The server is busy. Try again in a moment.");
        }
        log.error("{} failed", path, cause);
        return ApiResponse.error(500, "The server had an internal error. See its log.");
    }
}
