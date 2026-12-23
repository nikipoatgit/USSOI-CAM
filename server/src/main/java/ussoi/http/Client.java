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

/** Who is calling: the address for rate limits, and whether the way here is encrypted. */
public record Client(String address, boolean secure) {
    static Client of(Channel channel, HttpRequest request, Proxy proxy) {
        InetSocketAddress remote = (InetSocketAddress) channel.remoteAddress();
        return of(remote, channel.pipeline().get(SslHandler.class) != null, request, proxy);
    }

    static Client of(InetSocketAddress remote, boolean tls, HttpRequest request, Proxy proxy) {
        String address = remote.getAddress().getHostAddress();
        boolean secure = tls;
        if (proxy != Proxy.NONE && remote.getAddress().isLoopbackAddress()) {
            String original = proxy == Proxy.CLOUDFLARE
                    ? request.headers().get("CF-Connecting-IP", "") : lastForwardedFor(request);
            if (isAddress(original)) address = original;
            secure |= "https".equalsIgnoreCase(request.headers().get("X-Forwarded-Proto"));
        }
        return new Client(address, secure);
    }

    /** The entry added by the proxy itself. The ones before it are whatever the visitor sent. */
    private static String lastForwardedFor(HttpRequest request) {
        String all = String.join(",", request.headers().getAll("X-Forwarded-For"));
        return all.substring(all.lastIndexOf(',') + 1).strip();
    }

    /** Browsers always send Origin on WebSocket upgrades and POSTs. Phones and serial tools send none. */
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

    private static String withoutSuffix(String authority, String suffix) {
        String lower = authority.toLowerCase(Locale.ROOT);
        return lower.endsWith(suffix) ? lower.substring(0, lower.length() - suffix.length()) : lower;
    }

    private static boolean isAddress(String text) {
        return NetUtil.isValidIpV4Address(text) || NetUtil.isValidIpV6Address(text);
    }
}
