package com.github.nikipo.ussoi.network;

import okhttp3.HttpUrl;

/** The server address as typed by the user, made usable. */
public final class ServerAddress {

    private final HttpUrl base;

    private ServerAddress(HttpUrl base) {
        this.base = base;
    }

    /** Null if the text is not an address. Without a scheme, https is assumed. */
    public static ServerAddress parse(String typed) {
        String text = typed == null ? "" : typed.replaceAll("\\s", "");
        if (text.isEmpty()) return null;
        if (!text.contains("://")) text = "https://" + text;
        HttpUrl url = HttpUrl.parse(text);
        if (url == null) return null;
        return new ServerAddress(url.newBuilder().query(null).fragment(null).username("").password("").build());
    }

    public boolean isEncrypted() {
        return base.isHttps();
    }

    public HttpUrl login() {
        return base.newBuilder().addPathSegments("api/device/authenticate").build();
    }

    public HttpUrl control() {
        return base.newBuilder().addPathSegments("ws/device/control").build();
    }

    public HttpUrl tunnel(String tunnelId) {
        return base.newBuilder().addPathSegments("ws/device/data").addQueryParameter("tunnelId", tunnelId).build();
    }

    @Override
    public String toString() {
        return base.toString();
    }
}
