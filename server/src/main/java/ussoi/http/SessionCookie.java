package ussoi.http;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.cookie.CookieHeaderNames;
import io.netty.handler.codec.http.cookie.DefaultCookie;
import io.netty.handler.codec.http.cookie.ServerCookieDecoder;
import io.netty.handler.codec.http.cookie.ServerCookieEncoder;

/**
 * The browser's login cookie. It has another name on HTTPS, because browsers do not let a page on plain HTTP
 * replace a Secure cookie of the same name, and cookies are shared by all ports of a host.
 */
public final class SessionCookie {
    private static String name(boolean secure) {
        return secure ? "__Host-session" : "session";
    }

    /**
     * The login token from the request, or an empty string.
     *
     * @param secure whether the request came over HTTPS, see {@link ClientInfo#secure}
     */
    static String read(HttpRequest request, boolean secure) {
        String header = request.headers().get(HttpHeaderNames.COOKIE);
        if (header == null) return "";
        return ServerCookieDecoder.STRICT.decode(header).stream()
                .filter(c -> c.name().equals(name(secure))).map(c -> c.value()).findFirst().orElse("");
    }

    /**
     * The Set-Cookie value for a login. Scripts cannot read the cookie, and other sites cannot make the browser send
     * it.
     *
     * @param secure whether the request came over HTTPS
     */
    public static String set(String token, long maxAgeSeconds, boolean secure) {
        DefaultCookie cookie = new DefaultCookie(name(secure), token);
        cookie.setPath("/");
        cookie.setMaxAge(maxAgeSeconds);
        cookie.setHttpOnly(true);
        cookie.setSecure(secure);
        cookie.setSameSite(CookieHeaderNames.SameSite.Strict);
        return ServerCookieEncoder.STRICT.encode(cookie);
    }

    /** The Set-Cookie value that deletes the login cookie. */
    public static String clear(boolean secure) {
        return set("", 0, secure);
    }

    private SessionCookie() {}
}
