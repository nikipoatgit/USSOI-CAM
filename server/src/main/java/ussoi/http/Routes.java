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

/** The POST /api table. Checks the session and role before a handler runs, and turns failures into errors. */
public final class Routes {
    @FunctionalInterface
    public interface Handler {
        CompletableFuture<Reply> handle(Call call);
    }

    private record Route(Role needs, Handler handler) {}

    private static final Logger log = LoggerFactory.getLogger("Api");

    private final Map<String, Route> routes = new HashMap<>();
    private final UserStore users;

    public Routes(UserStore users) {
        this.users = users;
    }

    public void open(String path, Handler handler) {
        routes.put(path, new Route(null, handler));
    }

    public void secured(String path, Role needs, Handler handler) {
        routes.put(path, new Route(needs, handler));
    }

    CompletableFuture<Reply> dispatch(String path, String body, String sessionToken, Client client) {
        Route route = routes.get(path);
        if (route == null) return CompletableFuture.completedFuture(Reply.error(404, "There is no such API."));
        CompletableFuture<Reply> result;
        try {
            JsonNode json = parse(body);
            result = route.needs == null
                    ? route.handler.handle(new Call(json, null, client))
                    : authorize(route.needs, sessionToken)
                            .thenCompose(session -> route.handler.handle(new Call(json, session, client)));
        } catch (RuntimeException e) {
            result = CompletableFuture.failedFuture(e);
        }
        return result.exceptionally(e -> failure(path, e));
    }

    private CompletableFuture<UserStore.Session> authorize(Role needs, String token) {
        return users.findSession(Tokens.hash(token)).thenApply(found -> {
            UserStore.Session session = found.orElseThrow(() -> new ApiException(401, "Please log in."));
            if (!session.role().atLeast(needs)) {
                throw new ApiException(403, "This needs the " + needs.json() + " role.");
            }
            return session;
        });
    }

    private static JsonNode parse(String body) {
        if (body.isBlank()) return Reply.object();
        try {
            return Reply.JSON.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ApiException(400, "The request is not valid JSON.");
        }
    }

    private static Reply failure(String path, Throwable e) {
        Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        if (cause instanceof ApiException api) return Reply.error(api.status(), api.getMessage());
        if (cause instanceof RejectedExecutionException) {
            return Reply.error(503, "The server is busy. Try again in a moment.");
        }
        log.error("{} failed", path, cause);
        return Reply.error(500, "The server had an internal error. See its log.");
    }
}
