package ussoi.http;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.Config.Proxy;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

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
        assertEquals(new ClientInfo("9.9.9.9", true), ClientInfo.of(local, false, r, Proxy.CLOUDFLARE));
        assertEquals(new ClientInfo("127.0.0.1", false), ClientInfo.of(local, false, r, Proxy.NONE));
        assertEquals(new ClientInfo("7.7.7.7", true), ClientInfo.of(local, false, r, Proxy.FORWARDED));
        assertEquals("127.0.0.1", ClientInfo.of(local, false, request(), Proxy.FORWARDED).address());
        assertEquals(new ClientInfo("8.8.8.8", false), ClientInfo.of(remote, false, r, Proxy.CLOUDFLARE));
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
        assertTrue(ClientInfo.sameOrigin(request("Host", "gs.example.com")));
        assertTrue(ClientInfo.sameOrigin(request("Host", "gs.example.com", "Origin", "https://gs.example.com")));
        assertTrue(ClientInfo.sameOrigin(request("Host", "gs.example.com:443", "Origin", "https://GS.example.com")));
        assertTrue(ClientInfo.sameOrigin(request("Host", "10.0.0.5:8080", "Origin", "http://10.0.0.5:8080")));
        assertFalse(ClientInfo.sameOrigin(request("Host", "10.0.0.5:8080", "Origin", "http://10.0.0.5:3000")));
        assertFalse(ClientInfo.sameOrigin(request("Host", "gs.example.com", "Origin", "https://evil.example")));
        assertFalse(ClientInfo.sameOrigin(request("Host", "gs.example.com", "Origin", "null")));
        assertFalse(ClientInfo.sameOrigin(request("Host", "gs.example.com", "Origin", "//gs.example.com")));
    }

    @Test
    void staticFilesStayInsideTheRoot(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("dist/assets")).getParent();
        Files.writeString(root.resolve("index.html"), "home");
        Files.writeString(root.resolve("assets/app-1a2b.js"), "js");
        Files.writeString(dir.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("link.txt"), dir.resolve("secret.txt"));
        StaticFiles files = new StaticFiles(root, Runnable::run);

        FullHttpResponse asset = files.serve("/assets/app-1a2b.js", "").join();
        assertTrue(asset.headers().get("Cache-Control").contains("immutable"));
        assertEquals("text/javascript; charset=utf-8", asset.headers().get("Content-Type"));
        assertEquals("no-cache", files.serve("/", "").join().headers().get("Cache-Control"));
        assertEquals("home", files.serve("/admin", "").join().content().toString(StandardCharsets.UTF_8));
        for (String path : new String[]{"/../secret.txt", "//../secret.txt", "/link.txt", "/missing.js", "/a\0.txt",
                dir.resolve("secret.txt").toString()}) {
            assertEquals(404, files.serve(path, "").join().status().code(), path);
        }
    }

    @Test
    void aFileIsReadAgainOnlyAfterItChanged(@TempDir Path root) throws Exception {
        Path page = Files.writeString(root.resolve("index.html"), "old");
        StaticFiles files = new StaticFiles(root, Runnable::run);
        byte[] first = files.serve("/", "").join().content().array();
        assertSame(first, files.serve("/", "").join().content().array(), "all downloads share one copy");
        Files.writeString(page, "newer");
        assertEquals("newer", files.serve("/", "").join().content().toString(StandardCharsets.UTF_8));
    }

    @Test
    void textGoesOutCompressedToThoseWhoTakeIt(@TempDir Path root) throws Exception {
        String text = "the same words ".repeat(100);
        Files.writeString(root.resolve("index.html"), text);
        Files.writeString(root.resolve("photo.png"), text);
        StaticFiles files = new StaticFiles(root, Runnable::run);

        for (String accept : new String[]{"gzip, deflate, br", "br;q=1.0, GZIP;q=0.5", "deflate,gzip ; q=1"}) {
            FullHttpResponse small = files.serve("/", accept).join();
            assertEquals("gzip", small.headers().get("Content-Encoding"), accept);
            assertEquals("accept-encoding", small.headers().get("Vary"));
            assertEquals("text/html; charset=utf-8", small.headers().get("Content-Type"));
            assertTrue(small.content().readableBytes() < text.length() / 3);
            try (var in = new GZIPInputStream(new ByteArrayInputStream(small.content().array()))) {
                assertEquals(text, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        for (String accept : new String[]{"", "br", "gzip;q=0", "gzip; q=0.000", ";", ","}) {
            FullHttpResponse plain = files.serve("/", accept).join();
            assertNull(plain.headers().get("Content-Encoding"), accept);
            assertEquals("accept-encoding", plain.headers().get("Vary"), "caches must keep both apart");
            assertEquals(text, plain.content().toString(StandardCharsets.UTF_8));
        }
        assertNull(files.serve("/photo.png", "gzip").join().headers().get("Content-Encoding"));
    }

    @Test
    void connectionsAreLimitedPerAddressAndInTotal() throws Exception {
        ConnectionLimit limit = new ConnectionLimit(5, 2);
        InetAddress one = InetAddress.getByName("192.0.2.1");
        InetAddress local = InetAddress.getByName("127.0.0.1");
        assertTrue(limit.tryOpen(one) && limit.tryOpen(one));
        assertFalse(limit.tryOpen(one));
        limit.release(one);
        assertTrue(limit.tryOpen(one));
        assertTrue(limit.tryOpen(InetAddress.getByName("2001:db8::1")));
        assertTrue(limit.tryOpen(local) && limit.tryOpen(local), "everybody behind a proxy has this address");
        assertFalse(limit.tryOpen(local), "but the total counts");
    }

    @Test
    void anUnfinishedRequestEndsTheConnectionHoweverItTrickles() {
        EmbeddedChannel channel = new EmbeddedChannel(new RequestDeadline(1000));
        channel.freezeTime();
        RequestDeadline deadline = channel.pipeline().get(RequestDeadline.class);
        channel.writeInbound("complete");
        deadline.requestComplete();
        channel.advanceTimeBy(5, TimeUnit.SECONDS);
        channel.runScheduledPendingTasks();
        assertTrue(channel.isOpen(), "waiting for the next request is no offence");
        for (int i = 0; i < 9; i++) {
            channel.writeInbound("x");
            channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
            channel.runScheduledPendingTasks();
            assertTrue(channel.isOpen());
        }
        channel.advanceTimeBy(100, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
        assertFalse(channel.isOpen());
    }
}
