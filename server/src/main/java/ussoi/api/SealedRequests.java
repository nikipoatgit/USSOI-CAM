package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.Challenges;
import ussoi.auth.Passwords;
import ussoi.auth.RateLimiter;
import ussoi.auth.SealedBox;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.CompletableFuture;

/**
 * Requests that carry a password. They are accepted only encrypted and only once, see proto/README.md.
 * The client first gets the public key and a challenge from {@code /api/key}, then sends its fields as {@code sealed}.
 * The key is made at the start of the server and stored nowhere.
 */
public final class SealedRequests {
    /** Room for every field at its longest. */
    private static final int MAX_SEALED = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger("ussoi.Api");

    private final SealedBox box = new SealedBox();
    private final Challenges challenges = new Challenges(System::currentTimeMillis);
    private final RateLimiter keyLimit = new RateLimiter(60, 60_000, System::currentTimeMillis);
    private final Passwords crypto;

    /** Makes the key pair. The threads of crypto also do the decryption, which is too slow for an event loop. */
    public SealedRequests(Passwords crypto) {
        this.crypto = crypto;
    }

    /** Adds {@code /api/key} to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.open("/api/key", this::key);
    }

    /** Answers with the public key and a new challenge. At most 60 a minute for each address. */
    private CompletableFuture<Reply> key(Call call) {
        if (!keyLimit.tryAcquire(call.client().address())) {
            log.warn("too many requests for the key from {}", call.client().address());
            throw new ApiException(429, "Too many attempts. Wait a minute and try again.");
        }
        return CompletableFuture.completedFuture(Reply.of(Reply.object()
                .put("publicKey", box.publicKey()).put("challenge", challenges.issue())));
    }

    /**
     * Wraps a handler so that it gets the decrypted fields as the body of its call.
     *
     * @param path the path of the route, which the client has encrypted for: a request does not work on another path
     */
    Routes.Handler opened(String path, Routes.Handler handler) {
        return call -> {
            String sealed = call.raw("sealed", MAX_SEALED);
            return crypto.run(() -> open(path, sealed, call))
                    .thenCompose(body -> handler.handle(new Call(body, call.session(), call.client())));
        };
    }

    /**
     * Decrypts the fields and uses up their challenge. Failures are a 5xx, because a phone does not retry a 4xx, and a
     * restart or a slow login must not stop it.
     */
    private JsonNode open(String path, String sealed, Call call) {
        JsonNode body;
        try {
            body = JSON.readTree(box.open(path, sealed));
        } catch (GeneralSecurityException | IOException e) {
            throw new ApiException(503, "The server could not decrypt this. It may have just restarted. Try again.");
        }
        if (!challenges.redeem(body.path("challenge").asText())) {
            log.warn("{} with a used or expired challenge from {}", path, call.client().address());
            throw new ApiException(503, "This took too long. Try again.");
        }
        return body;
    }
}
