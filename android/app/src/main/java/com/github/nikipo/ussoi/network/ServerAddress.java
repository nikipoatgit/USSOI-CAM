package com.github.nikipo.ussoi.network;

import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/** The server address as typed by the user, made usable. */
public final class ServerAddress {

    /** Hosts that only the local network can reach: private IPv4 and IPv6 addresses and mDNS names. */
    private static final Pattern LOCAL_HOST = Pattern.compile(
            "localhost|.+\\.local|(10|127)(\\.\\d+){3}|(192\\.168|169\\.254|172\\.(1[6-9]|2\\d|3[01]))(\\.\\d+){2}"
                    + "|::1|f[cd][0-9a-f]{2}:.*|fe[89ab][0-9a-f]:.*");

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

    /** Whether both texts lead to the same server. */
    public static boolean same(String one, String other) {
        ServerAddress a = parse(one);
        ServerAddress b = parse(other);
        return a != null && b != null && a.base.equals(b.base);
    }

    /** True if the traffic is readable for others and leaves the local network. */
    public boolean isExposed() {
        return !base.isHttps() && !LOCAL_HOST.matcher(base.host()).matches();
    }

    public HttpUrl key() {
        return base.newBuilder().addPathSegments("api/key").build();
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

    public HttpUrl shell(String shellId) {
        return base.newBuilder().addPathSegments("ws/device/shell").addQueryParameter("shellId", shellId).build();
    }

    public HttpUrl browse(String browseId) {
        return base.newBuilder().addPathSegments("ws/device/browse").addQueryParameter("browseId", browseId).build();
    }

    public HttpUrl download(String downloadId) {
        return base.newBuilder().addPathSegments("ws/device/download").addQueryParameter("downloadId", downloadId).build();
    }

    @Override
    public String toString() {
        return base.toString();
    }
}
