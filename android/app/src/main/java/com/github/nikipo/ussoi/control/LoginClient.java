package com.github.nikipo.ussoi.control;

import android.util.Base64;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.network.NetworkErrors;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** The two-step HTTP login. Results come on an OkHttp thread, at most one per login. */
final class LoginClient {

    interface Listener {
        void onToken(String token);

        /** Trying again with the same settings cannot work. */
        void onRefused(String reason);

        void onFailed(String reason);
    }

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    /** The most that the server's RSA-2048 key can carry with OAEP and SHA-256. */
    private static final int MAX_SECRET_BYTES = 190;

    private final OkHttpClient client;
    private final SessionConfig config;
    private volatile Attempt current;

    LoginClient(OkHttpClient client, SessionConfig config) {
        // A redirect would turn the POST into a GET; the user has to enter the real address instead.
        // OkHttp must not resend a login whose answer was lost: its challenge works once, so the second one is
        // refused. The next attempt asks for a new challenge.
        this.client = client.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(20, TimeUnit.SECONDS).build();
        this.config = config;
    }

    void login(Listener listener) {
        cancel();
        Attempt attempt = new Attempt(listener);
        current = attempt;
        attempt.fetchKey();
    }

    void cancel() {
        Attempt attempt = current;
        current = null;
        if (attempt != null) attempt.cancel();
    }

    private interface Step {
        void run(JSONObject answer) throws JSONException, GeneralSecurityException;
    }

    private final class Attempt {
        private final Listener listener;
        private Call call;
        private volatile boolean cancelled;

        Attempt(Listener listener) {
            this.listener = listener;
        }

        void fetchKey() {
            try {
                post(new JSONObject().put("type", "getKey"), this::sendCredentials);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }

        private void sendCredentials(JSONObject key) throws JSONException, GeneralSecurityException {
            byte[] secret = new JSONObject()
                    .put("roomId", config.room)
                    .put("roomPwd", config.password)
                    .put("challenge", key.getString("challenge"))
                    .toString().getBytes(StandardCharsets.UTF_8);
            if (secret.length > MAX_SECRET_BYTES) {
                // The server creates no such room, so trying again cannot help.
                listener.onRefused("The room and password are too long together. Check them in the app.");
                return;
            }
            post(new JSONObject()
                            .put("type", "login")
                            .put("deviceId", config.deviceId)
                            .put("deviceName", config.phoneName)
                            .put("appVersion", BuildConfig.VERSION_NAME)
                            .put("protocolVersion", Protocol.VERSION)
                            .put("data", encrypt(secret, key.getString("publicKey"))),
                    answer -> listener.onToken(answer.getString("deviceToken")));
        }

        private synchronized void post(JSONObject body, Step next) {
            if (cancelled) return;
            Request request = new Request.Builder()
                    .url(config.server.login())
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
                    } catch (JSONException | GeneralSecurityException | IllegalArgumentException e) {
                        listener.onFailed("The server's login answer was not understood. Is this a USSOI 3 server?");
                    }
                }
            });
        }

        private void reportFailure(IOException error) {
            // Not call.isCanceled(): that is also true after the call timeout, which has to be reported.
            if (!cancelled) listener.onFailed(NetworkErrors.describe(error));
        }

        private void reportHttpError(Response response, String body) {
            int status = response.code();
            if (status == 401) {
                listener.onRefused(serverMessage(body, "The room or password is wrong."));
            } else if (status == 426) {
                listener.onRefused(serverMessage(body, "The app and the server have different versions."));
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

    private static String serverMessage(String body, String otherwise) {
        try {
            String message = new JSONObject(body).optString("error");
            return message.isEmpty() ? otherwise : message;
        } catch (JSONException e) {
            return otherwise;
        }
    }

    private static String encrypt(byte[] secret, String publicKeyPem) throws GeneralSecurityException {
        String base64 = publicKeyPem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        PublicKey key = KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.decode(base64, Base64.DEFAULT)));
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        // Android's default for this name uses SHA-1 in MGF1; the server expects SHA-256.
        cipher.init(Cipher.ENCRYPT_MODE, key, new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256,
                PSource.PSpecified.DEFAULT));
        return Base64.encodeToString(cipher.doFinal(secret), Base64.NO_WRAP);
    }
}
