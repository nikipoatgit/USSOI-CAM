package ussoi.http;

import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
    void proxyHeadersCountOnlyFromLoopbackWhenTrusted() {
        HttpRequest r = request("CF-Connecting-IP", "9.9.9.9", "X-Forwarded-Proto", "https");
        InetSocketAddress local = new InetSocketAddress("127.0.0.1", 1);
        InetSocketAddress remote = new InetSocketAddress("8.8.8.8", 1);
        assertEquals(new Client("9.9.9.9", true), Client.of(local, false, r, true));
        assertEquals(new Client("127.0.0.1", false), Client.of(local, false, r, false));
        assertEquals(new Client("8.8.8.8", false), Client.of(remote, false, r, true));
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
    }

    @Test
    void staticFilesStayInsideTheRoot(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("dist/assets")).getParent();
        Files.writeString(root.resolve("index.html"), "home");
        Files.writeString(root.resolve("assets/app-1a2b.js"), "js");
        Files.writeString(dir.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("link.txt"), dir.resolve("secret.txt"));
        StaticFiles files = new StaticFiles(root);

        FullHttpResponse asset = files.get("/assets/app-1a2b.js");
        assertTrue(asset.headers().get("Cache-Control").contains("immutable"));
        assertEquals("text/javascript; charset=utf-8", asset.headers().get("Content-Type"));
        assertEquals("no-cache", files.get("/").headers().get("Cache-Control"));
        assertEquals("home", files.get("/admin").content().toString(StandardCharsets.UTF_8));
        for (String path : new String[]{"/../secret.txt", "//../secret.txt", "/link.txt", "/missing.js", "/a\0.txt",
                dir.resolve("secret.txt").toString()}) {
            assertEquals(404, files.get(path).status().code(), path);
        }
    }
}
