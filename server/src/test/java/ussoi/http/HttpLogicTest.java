package ussoi.http;

import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.Config.Proxy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HttpLogicTest {
    private static HttpRequest request(String... headers) {
        HttpRequest r = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/");
        for (int i = 0; i < headers.length; i += 2) r.headers().set(headers[i], headers[i + 1]);
        return r;
    }

    @Test
    void onlyTheHeaderOfTheConfiguredProxyCountsAndOnlyFromLoopback() {
        HttpRequest r = request("CF-Connecting-IP", "9.9.9.9", "X-Forwarded-Proto", "https",
                "X-Forwarded-For", "6.6.6.6, 7.7.7.7");
        InetSocketAddress local = new InetSocketAddress("127.0.0.1", 1);
        InetSocketAddress remote = new InetSocketAddress("8.8.8.8", 1);
        assertEquals(new Client("9.9.9.9", true), Client.of(local, false, r, Proxy.CLOUDFLARE));
        assertEquals(new Client("127.0.0.1", false), Client.of(local, false, r, Proxy.NONE));
        assertEquals(new Client("7.7.7.7", true), Client.of(local, false, r, Proxy.FORWARDED));
        assertEquals("127.0.0.1", Client.of(local, false, request(), Proxy.FORWARDED).address());
        assertEquals(new Client("8.8.8.8", false), Client.of(remote, false, r, Proxy.CLOUDFLARE));
    }

    @Test
    void httpsAndHttpLoginsDoNotShareACookie() {
        HttpRequest both = request("Cookie", SessionCookie.set("a", 9, true).split(";")[0] + "; "
                + SessionCookie.set("b", 9, false).split(";")[0]);
        assertEquals("a", SessionCookie.read(both, true));
        assertEquals("b", SessionCookie.read(both, false));
        assertEquals("", SessionCookie.read(request("Cookie", "session=b"), true));
    }

    @Test
    void originMustMatchHost() {
        assertTrue(Client.sameOrigin(request("Host", "gs.example.com")));
        assertTrue(Client.sameOrigin(request("Host", "gs.example.com", "Origin", "https://gs.example.com")));
        assertTrue(Client.sameOrigin(request("Host", "gs.example.com:443", "Origin", "https://GS.example.com")));
        assertTrue(Client.sameOrigin(request("Host", "10.0.0.5:8080", "Origin", "http://10.0.0.5:8080")));
        assertFalse(Client.sameOrigin(request("Host", "10.0.0.5:8080", "Origin", "http://10.0.0.5:3000")));
        assertFalse(Client.sameOrigin(request("Host", "gs.example.com", "Origin", "https://evil.example")));
        assertFalse(Client.sameOrigin(request("Host", "gs.example.com", "Origin", "null")));
        assertFalse(Client.sameOrigin(request("Host", "gs.example.com", "Origin", "//gs.example.com")));
    }

    @Test
    void staticFilesStayInsideTheRoot(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("dist/assets")).getParent();
        Files.writeString(root.resolve("index.html"), "home");
        Files.writeString(root.resolve("assets/app-1a2b.js"), "js");
        Files.writeString(dir.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("link.txt"), dir.resolve("secret.txt"));
        StaticFiles files = new StaticFiles(root, Runnable::run);

        FullHttpResponse asset = files.serve("/assets/app-1a2b.js").join();
        assertTrue(asset.headers().get("Cache-Control").contains("immutable"));
        assertEquals("text/javascript; charset=utf-8", asset.headers().get("Content-Type"));
        assertEquals("no-cache", files.serve("/").join().headers().get("Cache-Control"));
        assertEquals("home", files.serve("/admin").join().content().toString(StandardCharsets.UTF_8));
        for (String path : new String[]{"/../secret.txt", "//../secret.txt", "/link.txt", "/missing.js", "/a\0.txt",
                dir.resolve("secret.txt").toString()}) {
            assertEquals(404, files.serve(path).join().status().code(), path);
        }
    }
}
