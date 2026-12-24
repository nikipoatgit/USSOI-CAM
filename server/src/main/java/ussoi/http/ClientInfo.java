package ussoi.http;

import io.netty.channel.Channel;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.NetUtil;
import ussoi.Config.Proxy;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Locale;

/**
 * Who is calling: the address for rate limits, and whether the way here is encrypted. Made for each HTTP request.
 *
 * @param address IP address as text; behind a trusted proxy that of the visitor, not of the proxy
 * @param secure true for TLS to this server, or to a trusted proxy in front of it
 */
public record ClientInfo(String address, boolean secure) {
    static ClientInfo of(Channel channel, HttpRequest request, Proxy proxy) {
        InetSocketAddress remote = (InetSocketAddress) channel.remoteAddress();
        return of(remote, channel.pipeline().get(SslHandler.class) != null, request, proxy);
    }

    /**
     * Headers of a proxy count only if one is configured and the connection comes from this computer. Anybody else
     * could send them too.
     *
     * @param remote the other end of the connection
     * @param tls whether the connection itself uses TLS
     */
    static ClientInfo of(InetSocketAddress remote, boolean tls, HttpRequest request, Proxy proxy) {
        String address = remote.getAddress().getHostAddress();
        boolean secure = tls;
        if (proxy != Proxy.NONE && remote.getAddress().isLoopbackAddress()) {
            String original = proxy == Proxy.CLOUDFLARE
                    ? request.headers().get("CF-Connecting-IP", "") : lastForwardedFor(request);
            if (isAddress(original)) address = original;
            secure |= "https".equalsIgnoreCase(request.headers().get("X-Forwarded-Proto"));
        }
        return new ClientInfo(address, secure);
    }

    /** The entry added by the proxy itself. The ones before it are whatever the visitor sent. */
    private static String lastForwardedFor(HttpRequest request) {
        String all = String.join(",", request.headers().getAll("X-Forwarded-For"));
        return all.substring(all.lastIndexOf(',') + 1).strip();
    }

    /**
     * False if a page of another site sent this request. Browsers always send Origin on WebSocket upgrades and POSTs.
     * Phones and serial tools send none, so a request without it is fine.
     */
    static boolean sameOrigin(HttpRequest request) {
        String origin = request.headers().get(HttpHeaderNames.ORIGIN);
        if (origin == null) return true;
        String host = request.headers().get(HttpHeaderNames.HOST);
        if (host == null) return false;
        try {
            URI uri = URI.create(origin);
            if (uri.getScheme() == null || uri.getHost() == null) return false;
            String suffix = uri.getScheme().equalsIgnoreCase("https") ? ":443" : ":80";
            return withoutSuffix(uri.getRawAuthority(), suffix).equals(withoutSuffix(host, suffix));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** In lower case and without the default port, which one header may name and the other leave out. */
    private static String withoutSuffix(String authority, String suffix) {
        String lower = authority.toLowerCase(Locale.ROOT);
        return lower.endsWith(suffix) ? lower.substring(0, lower.length() - suffix.length()) : lower;
    }

    private static boolean isAddress(String text) {
        return NetUtil.isValidIpV4Address(text) || NetUtil.isValidIpV6Address(text);
    }
}
