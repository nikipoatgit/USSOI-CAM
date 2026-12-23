package com.github.nikipo.ussoi.network;

import androidx.annotation.NonNull;

import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/** One WebSocket to the server, used once. Listener calls come from OkHttp's thread; {@code onEnd} comes at most once. */
public final class ServerSocket {

    public interface Listener {
        void onOpen();

        void onMessage(ByteString bytes);

        /** @param code a WebSocket close code, or 0 (LOST) if the connection broke */
        void onEnd(int code, String reason);
    }

    private final AtomicBoolean ended = new AtomicBoolean();
    private final WebSocket socket;
    private volatile boolean opened;

    public ServerSocket(OkHttpClient client, HttpUrl url, String token, Listener listener) {
        Request request = new Request.Builder().url(url).header("Authorization", "Bearer " + token).build();
        socket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(@NonNull WebSocket ws, @NonNull Response response) {
                opened = true;
                if (!ended.get()) listener.onOpen();
            }

            @Override
            public void onMessage(@NonNull WebSocket ws, @NonNull ByteString bytes) {
                if (!ended.get()) listener.onMessage(bytes);
            }

            @Override
            public void onClosing(@NonNull WebSocket ws, int code, @NonNull String reason) {
                ws.close(CloseCodes.NORMAL, null);
                end(code, reason);
            }

            @Override
            public void onFailure(@NonNull WebSocket ws, @NonNull Throwable error, Response response) {
                if (response == null) {
                    end(CloseCodes.LOST, NetworkErrors.describe(error));
                } else {
                    end(CloseCodes.fromHttpStatus(response.code()),
                            "The server refused the connection (HTTP " + response.code() + ").");
                }
            }

            private void end(int code, String reason) {
                if (ended.compareAndSet(false, true)) listener.onEnd(code, reason);
            }
        });
    }

    /** False if the socket is closed or its queue is full: the message was not taken. */
    public boolean send(ByteString bytes) {
        return socket.send(bytes);
    }

    public long queuedBytes() {
        return socket.queueSize();
    }

    /** Ends the socket without a further {@code onEnd}. */
    public void close() {
        ended.set(true);
        if (!opened || !socket.close(CloseCodes.NORMAL, null)) socket.cancel();
    }

    /** Ends the socket at once, without telling the server. For a network that is already gone. */
    public void abort() {
        ended.set(true);
        socket.cancel();
    }
}
