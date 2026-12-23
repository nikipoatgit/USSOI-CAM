package ussoi.http;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.cookie.CookieHeaderNames;
import io.netty.handler.codec.http.cookie.DefaultCookie;
import io.netty.handler.codec.http.cookie.ServerCookieDecoder;
import io.netty.handler.codec.http.cookie.ServerCookieEncoder;

/** The browser's login cookie. */
public final class SessionCookie {
    private static final String NAME = "session";

    /** The token, or an empty string. */
    static String read(HttpRequest request) {
        String header = request.headers().get(HttpHeaderNames.COOKIE);
        if (header == null) return "";
        return ServerCookieDecoder.STRICT.decode(header).stream()
                .filter(c -> c.name().equals(NAME)).map(c -> c.value()).findFirst().orElse("");
    }

    public static String set(String token, long maxAgeSeconds, boolean secure) {
        DefaultCookie cookie = new DefaultCookie(NAME, token);
        cookie.setPath("/");
        cookie.setMaxAge(maxAgeSeconds);
        cookie.setHttpOnly(true);
        cookie.setSecure(secure);
        cookie.setSameSite(CookieHeaderNames.SameSite.Strict);
        return ServerCookieEncoder.STRICT.encode(cookie);
    }

    public static String clear(boolean secure) {
        return set("", 0, secure);
    }

    private SessionCookie() {}
}
