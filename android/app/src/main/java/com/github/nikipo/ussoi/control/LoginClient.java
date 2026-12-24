package com.github.nikipo.ussoi.control;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.network.NetworkErrors;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The two-step HTTP login: get the server's key and a challenge, then send the encrypted credentials.
 * Results come on an OkHttp thread, at most one per login. {@link Session} owns it and starts each login.
 */
final class LoginClient {

    /** Gets the result of one login, on an OkHttp thread. */
    interface Listener {
        /** The login worked. The token opens the control socket and all other sockets of this phone. */
        void onToken(String token);

        /** Trying again with the same settings cannot work. */
        void onRefused(String reason);

        /** App and server do not work together until one of them is updated. */
        void onWrongVersion(String reason);

        /** It did not work this time, but a later try may. */
        void onFailed(String reason);
    }

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    /** What the login is encrypted for. A server behind a path prefix still sees its own path. */
    private static final String LOGIN_PATH = "/api/auth/device";

    private final OkHttpClient client;
    private final SessionConfig config;
    /** The login that runs, or the last one. {@code null} after {@link #cancel()}. */
    private volatile Attempt current;

    LoginClient(OkHttpClient client, SessionConfig config) {
        // A redirect would turn the POST into a GET; the user has to enter the real address instead.
        // OkHttp must not resend a login whose answer was lost: its challenge works once, so the second one is
        // refused. The next attempt asks for a new challenge.
        this.client = client.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS).build();
        this.config = config;
    }

    /** Starts a login and cancels an earlier one. Returns at once. */
    void login(Listener listener) {
        cancel();
        Attempt attempt = new Attempt(listener);
        current = attempt;
        attempt.fetchKey();
    }

    /** Ends the current login. A result that is being delivered at this moment can still arrive. */
    void cancel() {
        Attempt attempt = current;
        current = null;
        if (attempt != null) attempt.cancel();
    }

    /** What to do with the answer of a successful call. */
    private interface Step {
        void run(JSONObject answer) throws JSONException, GeneralSecurityException;
    }

    /** One login. It is used once, so that a late answer cannot disturb the next login. */
    private final class Attempt {
        private final Listener listener;
        private Call call;
        private volatile boolean cancelled;

        Attempt(Listener listener) {
            this.listener = listener;
        }

        /** First step: asks for the server's public key and a challenge. */
        void fetchKey() {
            try {
                // The server checks the version here already, in case it encrypts in another way by now.
                post(config.server.publicKeyUrl(), new JSONObject().put("protocolVersion", Protocol.VERSION),
                        this::sendCredentials);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Second step: sends the encrypted credentials. The challenge in {@code key} works once. */
        private void sendCredentials(JSONObject key) throws JSONException, GeneralSecurityException {
            byte[] secret = new JSONObject()
                    .put("roomId", config.room)
                    .put("roomPassword", config.password)
                    .put("deviceId", config.deviceId)
                    .put("deviceName", config.phoneName)
                    .put("appVersion", BuildConfig.VERSION_NAME)
                    .putOpt("androidId", config.androidId)
                    .put("challenge", key.getString("challenge"))
                    .toString().getBytes(StandardCharsets.UTF_8);
            post(config.server.loginUrl(), new JSONObject()
                            .put("protocolVersion", Protocol.VERSION)
                            .put("sealed", SealedBox.seal(key.getString("publicKey"), LOGIN_PATH, secret)),
                    answer -> listener.onToken(answer.getString("deviceToken")));
        }

        /** Sends one call. Synchronized with {@link #cancel()}, so that no call starts after it. */
        private synchronized void post(HttpUrl url, JSONObject body, Step next) {
            if (cancelled) return;
            Request request = new Request.Builder()
                    .url(url)
                    .post(RequestBody.create(body.toString(), JSON))
                    .build();
            call = client.newCall(request);
            call.enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call c, @NonNull IOException e) {
                    reportFailure(e);
                }

                @Override
                public void onResponse(@NonNull Call c, @NonNull Response response) {
                    try (Response r = response) {
                        String text = r.body().string();
                        if (r.isSuccessful()) next.run(new JSONObject(text));
                        else reportHttpError(r, text);
                    } catch (IOException e) {
                        reportFailure(e);
                    } catch (JSONException | GeneralSecurityException | IllegalArgumentException
                             | IllegalStateException e) {
                        listener.onFailed("The server's login answer was not understood. Is this a USSOI 3 server?");
                    }
                }
            });
        }

        private void reportFailure(IOException error) {
            // Not call.isCanceled(): that is also true after the call timeout, which has to be reported.
            if (!cancelled) listener.onFailed(NetworkErrors.describe(error));
        }

        /** Tells apart a refusal (401), a wrong version (426) and what may work later. */
        private void reportHttpError(Response response, String body) {
            int status = response.code();
            if (status == 401) {
                listener.onRefused(serverMessage(body, "The room or password is wrong."));
            } else if (status == 426) {
                listener.onWrongVersion(serverMessage(body, "The app and the server have different versions."));
            } else if (status == 429) {
                listener.onFailed("Too many login attempts. The app waits and tries again.");
            } else if (response.isRedirect()) {
                listener.onFailed("The server moved to another address. Enter it in the app: "
                        + response.header("Location", "unknown"));
            } else if (status >= 500) {
                listener.onFailed("The server has a problem (HTTP " + status + ").");
            } else {
                listener.onFailed("No USSOI 3 server at this address (HTTP " + status + ").");
            }
        }

        synchronized void cancel() {
            cancelled = true;
            if (call != null) call.cancel();
        }
    }

    /** The {@code error} text of the server's JSON answer, or {@code otherwise} if it has none. */
    private static String serverMessage(String body, String otherwise) {
        try {
            String message = new JSONObject(body).optString("error");
            return message.isEmpty() ? otherwise : message;
        } catch (JSONException e) {
            return otherwise;
        }
    }
}
