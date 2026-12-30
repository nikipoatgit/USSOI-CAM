package com.github.nikipo.ussoi.network;

import com.github.nikipo.ussoi.control.Protocol;

import java.util.regex.Pattern;

import okhttp3.HttpUrl;

/** The server address as typed by the user, made usable. It also builds the address of each API call and socket. */
public final class ServerAddress {

    /** Hosts that only the local network can reach: private IPv4 and IPv6 addresses and mDNS names. */
    private static final Pattern LOCAL_HOST = Pattern.compile(
            "localhost|.+\\.local|(10|127)(\\.\\d+){3}|(192\\.168|169\\.254|172\\.(1[6-9]|2\\d|3[01]))(\\.\\d+){2}"
                    + "|::1|f[cd][0-9a-f]{2}:.*|fe[89ab][0-9a-f]:.*");

    /** Address of the server, with the path prefix if it has one. */
    private final HttpUrl base;

    private ServerAddress(HttpUrl base) {
        this.base = base;
    }

    /**
     * Reads a typed address. Without a scheme, https is assumed. Spaces, user name, query and fragment are left out.
     *
     * @param typed may be {@code null}
     * @return {@code null} if the text is not an address
     */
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

    /** For the server's public key and a login challenge. */
    public HttpUrl publicKeyUrl() {
        return base.newBuilder().addPathSegments("api/auth/public-key").build();
    }

    /** For the login of the phone. */
    public HttpUrl loginUrl() {
        return base.newBuilder().addPathSegments("api/auth/device").build();
    }

    /** The control socket. It names the version of the messages, so that the server can refuse before it greets. */
    public HttpUrl controlUrl() {
        return base.newBuilder().addPathSegments("ws/device/control")
                .addQueryParameter("protocol", String.valueOf(Protocol.VERSION)).build();
    }

    /**
     * The socket that is one path of a tunnel and carries packets.
     *
     * @param linkId names the connection to the serial device, for all its paths
     */
    public HttpUrl tunnelUrl(String tunnelId, String linkId) {
        return tunnelUrl(tunnelId).newBuilder().addQueryParameter("linkId", linkId).build();
    }

    /** The socket for the raw serial bytes of one tunnel. */
    public HttpUrl tunnelUrl(String tunnelId) {
        return base.newBuilder().addPathSegments("ws/device/tunnel").addQueryParameter("tunnelId", tunnelId).build();
    }

    /** The socket of one remote shell. The id comes from the server. */
    public HttpUrl shellUrl(String shellId) {
        return base.newBuilder().addPathSegments("ws/device/shell").addQueryParameter("shellId", shellId).build();
    }

    /** The socket of one browse session. The id comes from the server. */
    public HttpUrl browseUrl(String browseSessionId) {
        return base.newBuilder().addPathSegments("ws/device/browse")
                .addQueryParameter("browseSessionId", browseSessionId).build();
    }

    /** The socket of one download. The id comes from the server. */
    public HttpUrl downloadUrl(String downloadId) {
        return base.newBuilder().addPathSegments("ws/device/download").addQueryParameter("downloadId", downloadId).build();
    }

    @Override
    public String toString() {
        return base.toString();
    }
}
