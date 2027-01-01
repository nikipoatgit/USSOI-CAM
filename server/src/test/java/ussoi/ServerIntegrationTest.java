package ussoi;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.nio.ByteBuffer;
import org.junit.jupiter.api.Assumptions;
import tel.schich.libdatachannel.SessionDescriptionType;
import tel.schich.libdatachannel.PeerConnectionConfiguration;
import tel.schich.libdatachannel.PeerConnection;
import tel.schich.libdatachannel.DataChannelCallback;
import tel.schich.libdatachannel.DataChannel;
import ussoi.v1.IceCandidate;
import ussoi.v1.TunnelUdpRequest;
import ussoi.v1.TunnelTransport;
import ussoi.v1.TunnelSignal;
import ussoi.v1.TunnelLinkClosed;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.auth.FrameCipher;
import ussoi.auth.SealedBox;
import ussoi.auth.Totp;
import ussoi.auth.TestFrames;
import ussoi.auth.TestSealer;
import ussoi.v1.*;
import ussoi.v1.BrowseResponse;
import ussoi.v1.Call;
import ussoi.v1.CallList;
import ussoi.v1.Conversation;
import ussoi.v1.ConversationList;
import ussoi.v1.FolderEntry;
import ussoi.v1.FolderListing;
import ussoi.v1.ListConversations;
import ussoi.v1.MessageList;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;
import ussoi.v1.SyncCalls;
import ussoi.v1.TextMessage;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.stream.StreamSupport;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** A real server on a random port with a fake phone and fake browsers. */
class ServerIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DEVICE = UUID.randomUUID().toString();

    private record Http(int status, JsonNode body, String cookie) {}

    @TempDir
    Path dir;
    private final HttpClient client = HttpClient.newHttpClient();
    private final SealedBox phoneKey = new SealedBox();
    private final SealedBox pageKey = new SealedBox();
    private final Map<String, String> settings = new HashMap<>();
    /** Nobody answers there, so most tests run as if without internet. */
    private URI releases = URI.create("http://127.0.0.1:1/");
    private Server server;
    private String adminPassword;
    private String admin;

    @BeforeEach
    void start() throws Exception {
        startServer();
        admin = login("admin", adminPassword);
        assertEquals(200, postSealed("/api/rooms/create", admin, Map.of("roomId", "r1", "roomName", "Field", "password", "room-password")).status);
    }

    @AfterEach
    void stop() {
        server.close();
        client.close();
    }

    private void startServer() throws Exception {
        Properties p = new Properties();
        p.setProperty("http.port", "0");
        p.setProperty("http.bind", "127.0.0.1");
        p.setProperty("lan.announce", "false");
        p.setProperty("data.dir", dir.resolve("data").toString());
        p.setProperty("web.root", dir.resolve("web").toString());
        settings.forEach(p::setProperty);
        PrintStream console = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            server = new Server(Config.parse(p, Map.of()), releases);
            server.start();
        } finally {
            System.setOut(console);
        }
        Matcher m = Pattern.compile("password \"(.+?)\"").matcher(printed.toString(StandardCharsets.UTF_8));
        if (m.find()) adminPassword = m.group(1);
    }

    private Http post(String path, String cookie, Object body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.httpPort() + path))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (cookie != null) b.header("Cookie", cookie);
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Http(r.statusCode(), JSON.readTree(r.body()), r.headers().firstValue("Set-Cookie").orElse(null));
    }

    private JsonNode key() throws Exception {
        return post("/api/auth/public-key", null, Map.of()).body;
    }

    /** What browsers and phones send for a call with a password. */
    private Http postSealed(String path, String cookie, Map<String, ?> fields) throws Exception {
        return post(path, cookie, seal(key(), path, fields));
    }

    private static Map<String, Object> seal(JsonNode key, String path, Map<String, ?> fields) throws Exception {
        Map<String, Object> message = new HashMap<>(fields);
        message.put("challenge", key.get("challenge").asText());
        return Map.of("sealed", TestSealer.seal(key.get("publicKey").asText(), path, JSON.writeValueAsBytes(message)));
    }

    private String login(String user, String password) throws Exception {
        Http r = postSealed("/api/auth/login", null, Map.of("userId", user, "password", password));
        assertEquals(200, r.status);
        assertTrue(r.cookie.contains("HTTPOnly") && r.cookie.contains("SameSite=Strict"));
        assertFalse(r.cookie.contains("Secure"));
        return r.cookie.split(";")[0];
    }

    private String addUser(String id, String role) throws Exception {
        assertEquals(200, postSealed("/api/admin/users/create", admin,
                Map.of("userId", id, "name", id, "password", "password-" + id, "role", role, "allRooms", true)).status);
        return login(id, "password-" + id);
    }

    private Http phoneLogin(String roomPassword, int version) throws Exception {
        return phoneLogin(key(), roomPassword, version);
    }

    private Http phoneLogin(JsonNode key, String roomPassword, int version) throws Exception {
        Map<String, Object> body = new HashMap<>(seal(key, "/api/auth/device", Map.of("roomId", "r1",
                "roomPassword", roomPassword, "deviceId", DEVICE, "deviceName", "Drone", "appVersion", "3.0.0", "androidId", "a1b2")));
        body.put("protocolVersion", version);
        return post("/api/auth/device", null, body);
    }

    private String phoneToken() throws Exception {
        return phoneLogin("room-password", 3).body.get("deviceToken").asText();
    }

    private TestSocket socket(String path, String... headers) {
        return TestSocket.open(client, "ws://127.0.0.1:" + server.httpPort() + path, headers);
    }

    private TestSocket phone(String token) throws Exception {
        TestSocket phone = socket("/ws/device/control?protocol=3", "Authorization", "Bearer " + token);
        phone.await(Envelope.BodyCase.SERVER_HELLO);
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setAppVersion("3.0.0").setIcePublicKey(bytes(phoneKey)).setEncryptedBrowse(true)));
        return phone;
    }

    private TestSocket browser(String cookie) {
        return socket("/ws/browser/control?x=1&protocol=3&deviceId=" + DEVICE, "Cookie", cookie);
    }

    private static Envelope.Builder request(String id, Request.Builder request) {
        return Envelope.newBuilder().setRequestId(id).setRequest(request);
    }

    private static Request.Builder info() {
        return Request.newBuilder().setGetDeviceInfo(GetDeviceInfo.getDefaultInstance());
    }

    private static ByteString bytes(SealedBox key) {
        return ByteString.copyFrom(Base64.getDecoder().decode(key.publicKey()));
    }

    private static IceServers open(SealedBox key, String purpose, ByteString box) throws Exception {
        return IceServers.parseFrom(key.open(purpose, Base64.getEncoder().encodeToString(box.toByteArray())));
    }

    private StartStream.Builder start(String turnSelection) {
        return StartStream.newBuilder().setTurnSelection(turnSelection).setIcePublicKey(bytes(pageKey));
    }

    private static Request.Builder request(StartStream.Builder start) {
        return Request.newBuilder().setStartStream(start);
    }

    private Request.Builder takeOver() {
        return request(start("auto").setTakeOver(true));
    }

    private static ussoi.v1.Error refused(TestSocket page, String id, Request.Builder request) throws Exception {
        page.send(request(id, request));
        Envelope answer = page.await(Envelope.BodyCase.RESPONSE);
        assertEquals(id, answer.getRequestId());
        return answer.getResponse().getError();
    }

    /** Starts a stream and gives the servers that both sides decrypted, which must be the same. */
    private List<IceServer> startStream(TestSocket page, TestSocket phone, String id, String turnSelection) throws Exception {
        page.send(request(id, request(start(turnSelection).setSealedIceServers(ByteString.copyFromUtf8("forged")))));
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        StartStream start = asked.getRequest().getStartStream();
        assertTrue(start.getTurnSelection().isEmpty() && start.getIcePublicKey().isEmpty());
        IceServers forPhone = open(phoneKey, "ice for phone " + asked.getRequestId(), start.getSealedIceServers());
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId())
                .setResponse(Response.newBuilder().setOk(Ok.newBuilder().setSealedIceServers(ByteString.copyFromUtf8("forged")))));
        ByteString box = page.await(Envelope.BodyCase.RESPONSE).getResponse().getOk().getSealedIceServers();
        assertEquals(forPhone, open(pageKey, "ice for browser", box));
        assertThrows(Exception.class, () -> open(phoneKey, "ice for browser", box));
        return forPhone.getServersList();
    }

    private Http openShell(String cookie, String password) throws Exception {
        return postSealed("/api/admin/shell/open", cookie, Map.of("deviceId", DEVICE, "password", password));
    }

    private record OpenedShell(TestSocket phone, TestSocket page, String id) {}

    /** What the phone does: it opens its socket first and then answers. */
    private OpenedShell shell(TestSocket phone, String token) throws Exception {
        CompletableFuture<Http> asked = CompletableFuture.supplyAsync(() -> {
            try {
                return openShell(admin, adminPassword);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Envelope request = phone.await(Envelope.BodyCase.REQUEST);
        String id = request.getRequest().getOpenShell().getShellId();
        TestSocket phoneShell = socket("/ws/device/shell?shellId=" + id, "Authorization", "Bearer " + token);
        phone.send(Envelope.newBuilder().setRequestId(request.getRequestId()).setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        Http answer = asked.get(5, TimeUnit.SECONDS);
        assertEquals(id, answer.body.get("shellId").asText());
        return new OpenedShell(phoneShell, socket("/ws/admin/shell?shellId=" + id, "Cookie", admin), id);
    }

    private static byte[] shellData(String text) {
        return ShellMessage.newBuilder().setData(ByteString.copyFromUtf8(text)).build().toByteArray();
    }

    @Test
    void aShellIsOnlyForAdminsWithTheirPassword() throws Exception {
        String operator = addUser("op", "operator");
        assertEquals(403, openShell(operator, "password-op").status);
        assertEquals(400, post("/api/admin/shell/open", admin, Map.of("deviceId", DEVICE, "password", adminPassword)).status, "only encrypted");
        assertEquals(403, openShell(admin, "wrong-password").status);
        assertEquals(404, openShell(admin, adminPassword).status, "no such phone");
        String token = phoneToken();
        assertEquals("The phone is offline.", openShell(admin, adminPassword).body.get("error").asText());

        TestSocket phone = phone(token);
        for (String cookie : new String[]{operator, admin}) {
            TestSocket page = browser(cookie);
            assertEquals(ErrorCode.ERROR_CODE_FORBIDDEN,
                    refused(page, "s", Request.newBuilder().setOpenShell(OpenShell.newBuilder().setShellId("x"))).getCode());
        }
        assertTrue(phone.silentFor(200), "nothing of this reaches the phone");

        OpenedShell open = shell(phone, token);
        String other = login("admin", adminPassword);
        for (String cookie : new String[]{operator, other}) {
            assertEquals(4404, socket("/ws/admin/shell?shellId=" + open.id, "Cookie", cookie).closeCode());
        }
        assertEquals(4401, socket("/ws/admin/shell?shellId=" + open.id).closeCode());
        assertEquals(4401, socket("/ws/device/shell?shellId=" + open.id, "Authorization", "Bearer x").closeCode());
        assertEquals(4404, socket("/ws/admin/shell?shellId=" + open.id, "Cookie", admin).closeCode(), "one page only");
        open.phone.sendBytes(shellData("$ "));
        assertArrayEquals(shellData("$ "), open.page.nextBytes());
    }

    @Test
    void aShellCarriesBothWaysLogsLinesAndEndsWithEitherSide() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        OpenedShell first = shell(phone, token);
        first.page.sendBytes(ShellMessage.newBuilder().setSize(ShellSize.newBuilder().setColumns(90_000).setRows(24)).build().toByteArray());
        assertEquals(500, ShellMessage.parseFrom(first.phone.nextBytes()).getSize().getColumns());
        first.page.sendBytes(shellData("ls /sd"));
        first.page.sendBytes(shellData("card\r"));
        assertArrayEquals(shellData("ls /sd"), first.phone.nextBytes());
        assertArrayEquals(shellData("card\r"), first.phone.nextBytes());
        first.phone.sendBytes(shellData("DCIM"));
        first.phone.sendBytes(ShellMessage.newBuilder().setExit(ShellExit.newBuilder().setCode(-9)).build().toByteArray());
        first.phone.close();
        assertArrayEquals(shellData("DCIM"), first.page.nextBytes());
        assertEquals(-9, ShellMessage.parseFrom(first.page.nextBytes()).getExit().getCode());
        assertEquals(1000, first.page.closeCode());

        JsonNode log = post("/api/admin/commands/list", admin,
                Map.of("deviceId", DEVICE, "from", 0, "to", System.currentTimeMillis() + 1000)).body;
        assertEquals("shell", log.get(0).get("command").asText());
        assertEquals("ls /sdcard", log.get(0).get("detail").asText());
        assertEquals("admin", log.get(0).get("userId").asText());
        assertEquals("open_shell", log.get(1).get("command").asText());
        assertEquals("ok", log.get(1).get("result").asText());

        OpenedShell second = shell(phone, token);
        OpenedShell third = shell(phone, token);
        assertEquals(4409, second.page.closeCode(), "a new one takes over");
        assertEquals(4409, second.phone.closeCode());
        third.page.close();
        assertEquals(1000, third.phone.closeCode());

        OpenedShell last = shell(phone, token);
        assertEquals(200, post("/api/auth/logout", admin, Map.of()).status);
        assertEquals(4401, last.page.closeCode());
        assertEquals(1000, last.phone.closeCode());
    }

    @Test
    void thePhoneSaysWhyThereIsNoShell() throws Exception {
        TestSocket phone = phone(phoneToken());
        CompletableFuture<Void> refusing = CompletableFuture.runAsync(() -> {
            try {
                Envelope request = phone.await(Envelope.BodyCase.REQUEST);
                phone.send(Envelope.newBuilder().setRequestId(request.getRequestId()).setResponse(Response.newBuilder()
                        .setError(ussoi.v1.Error.newBuilder().setCode(ErrorCode.ERROR_CODE_ANDROID_PERMISSION).setMessage("It is off."))));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Http answer = openShell(admin, adminPassword);
        refusing.join();
        assertEquals(409, answer.status);
        assertEquals("It is off.", answer.body.get("error").asText());
    }

    /** Runs a call that is answered only after the phone has done something. */
    @Test
    void adminsSeeANewerServer() throws Exception {
        assertEquals(403, post("/api/admin/updates/get", addUser("op", "operator"), Map.of()).status);
        JsonNode offline = post("/api/admin/updates/get", admin, Map.of()).body;
        assertEquals(Version.SERVER, offline.path("version").asText());
        assertTrue(offline.path("newerVersion").isNull());

        HttpServer github = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        github.createContext("/", exchange -> {
            byte[] list = "[{\"tag_name\":\"server-99.0.0\",\"prerelease\":false}]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, list.length);
            exchange.getResponseBody().write(list);
            exchange.close();
        });
        github.start();
        try {
            server.close();
            releases = URI.create("http://127.0.0.1:" + github.getAddress().getPort() + "/");
            startServer();
            String newer = null;
            for (int i = 0; i < 100 && newer == null; i++) {
                Thread.sleep(50);
                newer = post("/api/admin/updates/get", admin, Map.of()).body.path("newerVersion").textValue();
            }
            assertEquals("99.0.0", newer);
        } finally {
            github.stop(0);
        }
    }

    private CompletableFuture<Http> later(Callable<Http> call) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return call.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static void answer(TestSocket phone, Envelope request, Response.Builder response) {
        phone.send(Envelope.newBuilder().setRequestId(request.getRequestId()).setResponse(response));
    }

    private static Response.Builder ok() {
        return Response.newBuilder().setOk(Ok.getDefaultInstance());
    }

    private Http openBrowseSession(String cookie, String password) throws Exception {
        return postSealed("/api/admin/browse/open", cookie, Map.of("deviceId", DEVICE, "password", password,
                "key", Base64.getEncoder().encodeToString(BROWSE_KEY)));
    }

    private record Opened(TestSocket phone, TestSocket page, String id) {}

    private Opened browse(TestSocket phone, String token) throws Exception {
        CompletableFuture<Http> asked = later(() -> openBrowseSession(admin, adminPassword));
        Envelope request = phone.await(Envelope.BodyCase.REQUEST);
        OpenBrowseSession wanted = request.getRequest().getOpenBrowseSession();
        String id = wanted.getBrowseSessionId();
        TestSocket phoneSide = socket("/ws/device/browse?browseSessionId=" + id, "Authorization", "Bearer " + token);
        if (!wanted.getSealedKey().isEmpty()) {
            phoneSide.with(new TestFrames(phoneKey.open("browse for phone " + id, Base64.getEncoder().encodeToString(wanted.getSealedKey().toByteArray()))));
        }
        answer(phone, request, ok());
        assertEquals(id, asked.get(5, TimeUnit.SECONDS).body.get("browseSessionId").asText());
        return new Opened(phoneSide, socket("/ws/admin/browse?browseSessionId=" + id, "Cookie", admin).with(new TestFrames(BROWSE_KEY)), id);
    }

    /** The key that the page makes for a visit. */
    private static final byte[] BROWSE_KEY = FrameCipher.newKey();

    private static byte[] asks(int id, BrowseRequest.Builder what) {
        return BrowseMessage.newBuilder().setRequest(what.setId(id)).build().toByteArray();
    }

    private record Sending(TestSocket phone, String id) {}

    /** The phone has sent the head and answered. */
    private Sending download(TestSocket phone, String token, String browseSessionId, DownloadHeader.Builder head) throws Exception {
        CompletableFuture<Http> asked = later(() -> post("/api/admin/browse/start-download", admin, Map.of("browseSessionId", browseSessionId, "path", "/sdcard/x")));
        Envelope request = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals("/sdcard/x", request.getRequest().getOpenDownload().getPath());
        String id = request.getRequest().getOpenDownload().getDownloadId();
        TestSocket data = socket("/ws/device/download?downloadId=" + id, "Authorization", "Bearer " + token);
        data.sendBytes(head.build().toByteArray());
        answer(phone, request, ok());
        assertEquals(id, asked.get(5, TimeUnit.SECONDS).body.get("downloadId").asText());
        return new Sending(data, id);
    }

    private HttpRequest.Builder file(String id, String cookie) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.httpPort()
                + "/api/admin/browse/download-file?downloadId=" + id));
        return cookie == null ? b : b.header("Cookie", cookie);
    }

    private int fileStatus(String id, String cookie) throws Exception {
        return client.send(file(id, cookie).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private CompletableFuture<HttpResponse<byte[]>> fetch(String id) {
        return client.sendAsync(file(id, admin).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] random(int size) {
        byte[] bytes = new byte[size];
        new Random(1).nextBytes(bytes);
        return bytes;
    }

    @Test
    void browsingIsOnlyForAdminsWithTheirPassword() throws Exception {
        String operator = addUser("op", "operator");
        String token = phoneToken();
        TestSocket phone = phone(token);
        assertEquals(403, openBrowseSession(operator, "password-op").status);
        assertEquals(400, post("/api/admin/browse/open", admin, Map.of("deviceId", DEVICE, "password", adminPassword)).status, "only encrypted");
        assertEquals(400, postSealed("/api/admin/browse/open", admin, Map.of("deviceId", DEVICE, "password", adminPassword)).status, "a page without a key");
        assertEquals(403, openBrowseSession(admin, "wrong-password").status);
        TestSocket page = browser(admin);
        assertEquals(ErrorCode.ERROR_CODE_FORBIDDEN,
                refused(page, "b", Request.newBuilder().setOpenBrowseSession(OpenBrowseSession.newBuilder().setBrowseSessionId("x"))).getCode());
        assertEquals(ErrorCode.ERROR_CODE_FORBIDDEN,
                refused(page, "d", Request.newBuilder().setOpenDownload(OpenDownload.newBuilder().setPath("/x"))).getCode());
        assertTrue(phone.silentFor(200), "nothing of this reaches the phone");

        CompletableFuture<Http> asked = later(() -> openBrowseSession(admin, adminPassword));
        answer(phone, phone.await(Envelope.BodyCase.REQUEST), Response.newBuilder().setError(ussoi.v1.Error.newBuilder().setMessage("All are off.")));
        Http refused = asked.get(5, TimeUnit.SECONDS);
        assertEquals("All are off.", refused.body.get("unavailableReason").asText());
        String refusedId = refused.body.get("browseSessionId").asText();
        assertEquals(4404, socket("/ws/admin/browse?browseSessionId=" + refusedId, "Cookie", admin).closeCode());
        assertEquals(200, saved(admin, refusedId, Map.of("type", "contacts")).status, "good for what is saved");

        Opened open = browse(phone, token);
        String other = login("admin", adminPassword);
        assertEquals(4404, socket("/ws/admin/browse?browseSessionId=" + open.id, "Cookie", other).closeCode());
        assertEquals(4404, socket("/ws/admin/browse?browseSessionId=" + open.id, "Cookie", admin).closeCode(), "one page only");
        assertEquals(4404, socket("/ws/admin/shell?shellId=" + open.id, "Cookie", admin).closeCode());
        assertEquals(4401, socket("/ws/device/browse?browseSessionId=" + open.id, "Authorization", "Bearer x").closeCode());
        Map<String, String> wanted = Map.of("browseSessionId", open.id, "path", "/x");
        assertEquals(404, post("/api/admin/browse/start-download", other, wanted).status);
        assertEquals(403, post("/api/admin/browse/start-download", operator, wanted).status);

        // The shell and this share one limit, so that nobody gets twice the guesses.
        int status = 0;
        for (int i = 0; i < 11; i++) status = (i % 2 == 0 ? openBrowseSession(admin, "guess") : openShell(admin, "guess")).status;
        assertEquals(429, status);
    }

    @Test
    void browsingPassesBothWaysAndIsLogged() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Opened first = browse(phone, token);
        byte[] list = asks(1, BrowseRequest.newBuilder().setListFolder(ListFolder.newBuilder().setPath("/sdcard")));
        first.page.sendBytes(BrowseMessage.newBuilder().setAccess(BrowseAccess.getDefaultInstance()).build().toByteArray());
        first.page.sendBytes(list);
        first.page.sendBytes(list);
        byte[] contacts = asks(2, BrowseRequest.newBuilder().setListContacts(ListContacts.getDefaultInstance()));
        first.page.sendBytes(contacts);
        assertArrayEquals(list, first.phone.nextBytes(), "only requests pass");
        assertArrayEquals(list, first.phone.nextBytes());
        assertArrayEquals(contacts, first.phone.nextBytes());
        byte[] large = responses(1, false, BrowseResponse.newBuilder().setFolder(FolderListing.newBuilder()
                .addEntries(FolderEntry.newBuilder().setName("x".repeat(250_000)))));
        first.phone.sendBytes(large);
        assertArrayEquals(large, first.page.nextBytes(), "passed on as it is");

        JsonNode log = post("/api/admin/commands/list", admin,
                Map.of("deviceId", DEVICE, "from", 0, "to", System.currentTimeMillis() + 1000)).body;
        assertEquals(3, log.size());
        assertEquals("contacts", log.get(0).get("detail").asText());
        assertEquals("browse", log.get(1).get("command").asText());
        assertEquals("files", log.get(1).get("detail").asText());
        assertEquals("open_browse", log.get(2).get("command").asText());

        Opened second = browse(phone, token);
        assertEquals(4409, first.page.closeCode(), "a new one takes over");
        assertEquals(4409, first.phone.closeCode());
        second.page.close();
        assertEquals(1000, second.phone.closeCode());
        Opened third = browse(phone, token);
        assertEquals(200, post("/api/auth/logout", admin, Map.of()).status);
        assertEquals(4401, third.page.closeCode());
        assertEquals(1000, third.phone.closeCode());
    }

    private static byte[] responses(int id, boolean last, BrowseResponse.Builder response) {
        return BrowseMessage.newBuilder().setResponse(response.setId(id).setIsLast(last)).build().toByteArray();
    }

    private Http saved(String cookie, String browseSessionId, Map<String, Object> what) throws Exception {
        Map<String, Object> body = new HashMap<>(what);
        body.put("browseSessionId", browseSessionId);
        return post("/api/admin/browse/saved-data", cookie, body);
    }

    private BrowseResponse savedResponse(String browseSessionId, Map<String, Object> what) throws Exception {
        return BrowseResponse.parseFrom(new TestFrames(BROWSE_KEY).openSaved(
                Base64.getDecoder().decode(saved(admin, browseSessionId, what).body.get("response").asText())));
    }

    /** The phone answers and the browser has seen it. */
    private static void pass(Opened open, byte[] response) throws Exception {
        open.phone.sendBytes(response);
        assertArrayEquals(response, open.page.nextBytes());
    }

    @Test
    void whatWasSeenIsSavedAndReadWithoutThePhone() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Opened open = browse(phone, token);
        ByteString print = ByteString.copyFromUtf8("print");
        open.page.sendBytes(asks(1, BrowseRequest.newBuilder().setListFolder(ListFolder.newBuilder().setPath("/sd"))));
        open.phone.nextBytes();
        pass(open, responses(1, false, BrowseResponse.newBuilder().setFolder(FolderListing.newBuilder().addEntries(FolderEntry.newBuilder().setName("a")))));
        pass(open, responses(1, true, BrowseResponse.newBuilder().setFolder(FolderListing.newBuilder().addEntries(FolderEntry.newBuilder().setName("b"))).setFingerprint(print)));
        // The phone gave up in the middle, so there is no fingerprint.
        open.page.sendBytes(asks(2, BrowseRequest.newBuilder().setListFolder(ListFolder.newBuilder().setPath("/half"))));
        open.phone.nextBytes();
        pass(open, responses(2, true, BrowseResponse.newBuilder().setFolder(FolderListing.getDefaultInstance())));
        for (int day = 1; day <= 2; day++) {
            open.page.sendBytes(asks(2 + day, BrowseRequest.newBuilder().setListConversations(ListConversations.getDefaultInstance())));
            open.phone.nextBytes();
            pass(open, responses(2 + day, true, BrowseResponse.newBuilder().setFingerprint(print).setConversations(
                    ConversationList.newBuilder().addConversations(Conversation.newBuilder().setId(day).setTimestampMs(day)))));
        }
        MessageList.Builder messages = MessageList.newBuilder();
        for (int i = 1; i <= 130; i++) messages.addMessages(TextMessage.newBuilder().setId(i).setTimestampMs(i * 10).setConversationId(i % 13 == 0 ? 2 : 1).setText("m" + i));
        pass(open, responses(9, true, BrowseResponse.newBuilder().setMessages(messages)));
        // The phone used the id of a deleted message again.
        pass(open, responses(10, true, BrowseResponse.newBuilder().setMessages(MessageList.newBuilder()
                .addMessages(TextMessage.newBuilder().setId(130).setTimestampMs(5000).setConversationId(2).setText("again")))));
        Notification one = Notification.newBuilder().setId(1).setTimestampMs(1).setTitle("one").setIsActive(true).build();
        pass(open, responses(11, true, BrowseResponse.newBuilder().setNotifications(NotificationList.newBuilder().addNotifications(one).addActiveIds(1))));
        pass(open, BrowseMessage.newBuilder().setNotification(one.toBuilder().setId(2).setTimestampMs(2).setTitle("two")).build().toByteArray());
        pass(open, responses(12, true, BrowseResponse.newBuilder().setNotifications(NotificationList.newBuilder().addActiveIds(2))));

        open.page.sendBytes(asks(13, BrowseRequest.newBuilder().setSyncCalls(SyncCalls.getDefaultInstance())));
        open.phone.nextBytes();
        CallList.Builder calls = CallList.newBuilder();
        for (int i = 1; i <= 120; i++) calls.addCalls(Call.newBuilder().setId(i).setTimestampMs(i * 10).setType(Call.Type.TYPE_MISSED));
        pass(open, responses(13, true, BrowseResponse.newBuilder().setCalls(calls)));

        phone.close();
        Http offline = openBrowseSession(admin, adminPassword);
        assertEquals("The phone is offline.", offline.body.get("unavailableReason").asText());
        String id = offline.body.get("browseSessionId").asText();
        BrowseResponse folder = savedResponse(id, Map.of("type", "folder", "path", "/sd"));
        assertEquals(List.of("a", "b"), folder.getFolder().getEntriesList().stream().map(FolderEntry::getName).toList());
        assertEquals(print, folder.getFingerprint());
        assertEquals(0, saved(admin, id, Map.of("type", "folder", "path", "/half")).body.get("savedAt").asLong());
        assertEquals(List.of(2L, 1L), savedResponse(id, Map.of("type", "conversations")).getConversations().getConversationsList()
                .stream().map(Conversation::getId).toList(), "also the one that is gone from the phone");
        JsonNode last = saved(admin, id, Map.of("type", "conversations")).body;
        assertEquals(List.of(130L, 5000L), List.of(last.get("lastId").asLong(), last.get("lastTimestamp").asLong()));
        List<String> texts = savedResponse(id, Map.of("type", "messages", "conversationId", 2)).getMessages().getMessagesList().stream().map(TextMessage::getText).toList();
        assertEquals(11, texts.size());
        assertEquals(List.of("again", "m130", "m117"), texts.subList(0, 3));
        MessageList newest = savedResponse(id, Map.of("type", "messages", "conversationId", 1)).getMessages();
        assertTrue(newest.getHasMore());
        TextMessage end = newest.getMessages(newest.getMessagesCount() - 1);
        MessageList older = savedResponse(id, Map.of("type", "messages", "conversationId", 1, "beforeTimestamp", end.getTimestampMs(), "beforeId", end.getId())).getMessages();
        assertFalse(older.getHasMore());
        assertEquals(120, newest.getMessagesCount() + older.getMessagesCount());
        List<Notification> notes = savedResponse(id, Map.of("type", "notifications")).getNotifications().getNotificationsList();
        assertEquals(List.of("two true", "one false"), notes.stream().map(n -> n.getTitle() + " " + n.getIsActive()).toList());

        JsonNode call = saved(admin, id, Map.of("type", "calls")).body;
        assertEquals(List.of(120L, 1200L), List.of(call.get("lastId").asLong(), call.get("lastTimestamp").asLong()));
        assertTrue(call.get("hasMore").asBoolean());
        CallList rest = savedResponse(id, Map.of("type", "calls", "beforeTimestamp", 210, "beforeId", 21)).getCalls();
        assertEquals(20, rest.getCallsCount());
        assertEquals(20, rest.getCalls(0).getId());

        assertEquals(404, saved(login("admin", adminPassword), id, Map.of("type", "contacts")).status, "only this login");
        assertEquals(403, saved(addUser("op", "operator"), id, Map.of("type", "contacts")).status);
        assertEquals(400, saved(admin, id, Map.of("type", "secrets")).status);
        assertEquals(200, post("/api/admin/browse/delete-saved-data", admin, Map.of("browseSessionId", id)).status);
        assertEquals(0, savedResponse(id, Map.of("type", "notifications")).getNotifications().getNotificationsCount());
        assertEquals(0, savedResponse(id, Map.of("type", "messages", "conversationId", 1)).getMessages().getMessagesCount());
        assertEquals(0, saved(admin, id, Map.of("type", "folder", "path", "/sd")).body.get("savedAt").asLong());
    }

    @Test
    void browsingIsEncryptedOnBothSides() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Opened open = browse(phone, token);
        open.page.sendBytes(asks(1, BrowseRequest.newBuilder().setListFolder(ListFolder.newBuilder().setPath("/private-folder"))));
        open.phone.nextBytes();
        pass(open, responses(1, true, BrowseResponse.newBuilder().setMessages(MessageList.newBuilder()
                .addMessages(TextMessage.newBuilder().setId(1).setText("private-text")))));
        assertFalse(open.phone.received("private-folder") || open.page.received("private-text"));
        open.phone.with(null).sendBytes(responses(2, true, BrowseResponse.newBuilder()));
        assertEquals(1002, open.page.closeCode(), "an unencrypted answer ends it");

        // An app from before, such as 3.0.0, knows no keys and sends files only.
        TestSocket page = browser(admin);
        page.await(Envelope.BodyCase.SERVER_HELLO);
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setAppVersion("3.0.0").setIcePublicKey(bytes(phoneKey))));
        page.await(Envelope.BodyCase.DEVICE_HELLO);
        open = browse(phone, token);
        open.page.sendBytes(asks(1, BrowseRequest.newBuilder().setListFolder(ListFolder.newBuilder().setPath("/sd"))));
        open.phone.nextBytes();
        pass(open, responses(1, true, BrowseResponse.newBuilder().setFolder(FolderListing.getDefaultInstance())));
    }

    @Test
    void downloadsAFileAndAFolder() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Opened open = browse(phone, token);
        byte[] content = random(300_000);
        Sending file = download(phone, token, open.id, DownloadHeader.newBuilder().setFileName("Grüße \"1\".jpg").setSizeBytes(content.length));
        assertEquals(405, client.send(file(file.id, admin).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(401, fileStatus(file.id, null));
        assertEquals(404, fileStatus(file.id, login("admin", adminPassword)), "only the login that asked for it");
        assertEquals(403, client.send(file(file.id, admin).header("Origin", "https://evil.example").build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        CompletableFuture<HttpResponse<byte[]>> got = fetch(file.id);
        for (int at = 0; at < content.length; at += 65_536) {
            file.phone.sendBytes(Arrays.copyOfRange(content, at, Math.min(content.length, at + 65_536)));
        }
        file.phone.sendBytes(new byte[0]);
        HttpResponse<byte[]> answer = got.get(5, TimeUnit.SECONDS);
        assertArrayEquals(content, answer.body());
        assertEquals("300000", answer.headers().firstValue("Content-Length").orElseThrow());
        assertEquals("application/octet-stream", answer.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("nosniff", answer.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals("attachment; filename=\"Gr__e _1_.jpg\"; filename*=UTF-8''Gr%C3%BC%C3%9Fe%20%221%22.jpg",
                answer.headers().firstValue("Content-Disposition").orElseThrow());
        assertEquals(1000, file.phone.closeCode());
        assertEquals(404, fileStatus(file.id, admin), "an id works once");

        // It goes on when the page is closed.
        Sending folder = download(phone, token, open.id, DownloadHeader.newBuilder().setFileName("DCIM.zip"));
        open.page.close();
        assertEquals(1000, open.phone.closeCode());
        got = fetch(folder.id);
        folder.phone.sendBytes(random(50));
        folder.phone.sendBytes(new byte[0]);
        answer = got.get(5, TimeUnit.SECONDS);
        assertArrayEquals(random(50), answer.body());
        assertTrue(answer.headers().firstValue("Content-Length").isEmpty());

        Sending empty = download(phone, token, browse(phone, token).id, DownloadHeader.newBuilder().setFileName("a").setSizeBytes(0));
        got = fetch(empty.id);
        empty.phone.sendBytes(new byte[0]);
        assertEquals(0, got.get(5, TimeUnit.SECONDS).body().length);
    }

    @Test
    void aDownloadThatFailsIsNeverTakenForComplete() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Opened open = browse(phone, token);
        DownloadHeader.Builder folder = DownloadHeader.newBuilder().setFileName("a.zip");
        DownloadHeader.Builder file = DownloadHeader.newBuilder().setFileName("a").setSizeBytes(100);

        Sending lost = download(phone, token, open.id, folder);
        CompletableFuture<HttpResponse<byte[]>> got = fetch(lost.id);
        lost.phone.sendBytes(random(50));
        lost.phone.close();
        assertBroken(got);
        for (int size : new int[]{50, 150}) {
            Sending wrong = download(phone, token, open.id, file);
            got = fetch(wrong.id);
            wrong.phone.sendBytes(random(size));
            wrong.phone.sendBytes(new byte[0]);
            assertBroken(got);
            assertEquals(1000, wrong.phone.closeCode());
        }

        // The browser gives up, the login ends, the phone is removed.
        Sending left = download(phone, token, open.id, folder);
        HttpResponse<java.io.InputStream> half = client.send(file(left.id, admin).build(), HttpResponse.BodyHandlers.ofInputStream());
        half.body().close();
        assertEquals(1000, left.phone.closeCode());
        Sending removed = download(phone, token, open.id, folder);
        got = fetch(removed.id);
        String other = login("admin", adminPassword);
        Sending loggedOut = download(phone, token, open.id, folder);
        assertEquals(200, post("/api/admin/devices/delete", other, Map.of("deviceId", DEVICE)).status);
        assertEquals(1000, removed.phone.closeCode());
        assertBroken(got);
        assertEquals(1000, loggedOut.phone.closeCode());
    }

    @Test
    void aDownloadEndsWithTheLogin() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        Sending running = download(phone, token, browse(phone, token).id, DownloadHeader.newBuilder().setFileName("a.zip"));
        CompletableFuture<HttpResponse<byte[]>> got = fetch(running.id);
        running.phone.sendBytes(random(50));
        assertEquals(200, post("/api/auth/logout", admin, Map.of()).status);
        assertEquals(1000, running.phone.closeCode());
        assertBroken(got);
        assertEquals(401, fileStatus(running.id, admin));
    }

    /** Refused before it began, or cut off in the middle. */
    private static void assertBroken(CompletableFuture<HttpResponse<byte[]>> got) throws Exception {
        try {
            assertNotEquals(200, got.get(5, TimeUnit.SECONDS).statusCode());
        } catch (java.util.concurrent.ExecutionException e) {
            assertInstanceOf(java.io.IOException.class, e.getCause());
        }
    }

    @Test
    void aSlowBrowserHoldsThePhoneBack() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        int frames = 1000;
        byte[] frame = random(64 * 1024);
        Sending big = download(phone, token, browse(phone, token).id, DownloadHeader.newBuilder().setFileName("a").setSizeBytes((long) frames * frame.length));
        AtomicInteger sent = new AtomicInteger();
        CompletableFuture<Void> sending = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < frames; i++) {
                big.phone.sendBytes(frame);
                sent.incrementAndGet();
            }
            big.phone.sendBytes(new byte[0]);
        });
        Thread.sleep(500);
        int before = sent.get();
        assertTrue(before < frames / 2, "nobody has come for it yet, sent " + before);
        try (Socket raw = new Socket("127.0.0.1", server.httpPort())) {
            raw.setSoTimeout(5000);
            raw.getOutputStream().write(("GET /api/admin/browse/download-file?downloadId=" + big.id + " HTTP/1.1\r\nHost: x\r\nCookie: " + admin
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            Thread.sleep(1000);
            int stalled = sent.get();
            assertTrue(stalled < frames / 2, "it waits in the phone, sent " + stalled);
            byte[] all = raw.getInputStream().readAllBytes();
            assertArrayEquals(frame, Arrays.copyOfRange(all, all.length - frame.length, all.length));
            assertTrue(all.length > frames * frame.length);
        }
        sending.get(5, TimeUnit.SECONDS);
        assertEquals(1000, big.phone.closeCode());
    }

    @Test
    void answersAMalformedSocketRequest() throws Exception {
        try (java.net.Socket raw = new java.net.Socket("127.0.0.1", server.httpPort())) {
            raw.setSoTimeout(5000);
            raw.getOutputStream().write("GET /ws/browser/control?deviceId=x HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            byte[] start = raw.getInputStream().readNBytes(12);
            assertEquals("HTTP/1.1 400", new String(start, StandardCharsets.US_ASCII));
        }
    }

    @Test
    void phoneLoginRules() throws Exception {
        assertEquals(426, phoneLogin("room-password", 2).status);
        assertEquals(401, phoneLogin("wrong-password", 3).status);
        JsonNode key = key();
        assertEquals(200, phoneLogin(key, "room-password", 3).status);
        assertEquals(503, phoneLogin(key, "room-password", 3).status, "a challenge works once, and the phone retries");
        assertEquals(4401, socket("/ws/device/control?protocol=3", "Authorization", "Bearer nonsense").closeCode());
        assertEquals(4401, socket("/ws/device/control?protocol=3").closeCode());
    }

    @Test
    void everyVersionGetsAClearAnswer() throws Exception {
        for (int other : new int[]{2, 4}) {
            Http login = phoneLogin("room-password", other);
            assertEquals(426, login.status);
            assertTrue(login.body.get("error").asText().endsWith(other == 2 ? "Update the app." : "Update the server."));
            assertEquals(426, post("/api/auth/public-key", null, Map.of("protocolVersion", other)).status);
            assertEquals(4426, socket("/ws/device/control?protocol=" + other, "Authorization", "Bearer " + phoneToken()).closeCode());
            assertEquals(4426, socket("/ws/browser/control?deviceId=" + DEVICE + "&protocol=" + other, "Cookie", admin).closeCode());
        }
        assertEquals(200, post("/api/auth/public-key", null, Map.of("protocolVersion", 3)).status);
        assertEquals(4426, socket("/ws/device/control", "Authorization", "Bearer " + phoneToken()).closeCode());
    }

    @Test
    void passwordsAreAcceptedOnlyEncryptedOnceAndForTheirPath() throws Exception {
        String login = "/api/auth/login";
        Map<String, String> fields = Map.of("userId", "admin", "password", adminPassword);
        assertEquals(400, post(login, null, fields).status, "not encrypted");
        assertEquals(400, post("/api/rooms/create", admin, Map.of("roomId", "r2", "roomName", "R", "password", "room-password")).status);

        Map<String, Object> sealed = seal(key(), login, fields);
        assertEquals(503, post("/api/admin/users/set-password", admin, sealed).status, "made for another path");
        assertEquals(200, post(login, null, sealed).status);
        assertEquals(503, post(login, null, sealed).status, "a recorded login is useless");

        assertEquals(503, post(login, null, Map.of("sealed", "bm90IHNlYWxlZA==")).status);
        assertEquals(503, post(login, null, Map.of("sealed", "?")).status);
        assertEquals(401, postSealed("/api/admin/users/create", null, fields).status, "encryption does not replace the login");
    }

    @Test
    void requestsAndResponses() throws Exception {
        String operator = addUser("op", "operator");
        String viewer = addUser("view", "viewer");
        TestSocket phone = phone(phoneToken());
        TestSocket a = browser(operator);
        TestSocket b = browser(viewer);
        ServerHello helloA = a.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
        assertEquals(Role.ROLE_OPERATOR, helloA.getRole());
        assertTrue(helloA.getDeviceOnline());
        assertEquals("3.0.0", helloA.getDeviceHello().getAppVersion());
        String peerB = b.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getPeerId();

        // Same id from both. The answers must not mix, a forged peer_id must not count, and unknown fields must survive.
        UnknownFieldSet future = UnknownFieldSet.newBuilder()
                .addField(500, UnknownFieldSet.Field.newBuilder().addVarint(7).build()).build();
        a.send(request("1", takeOver()).setPeerId(peerB).setUnknownFields(future));
        Envelope fromA = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals(helloA.getPeerId(), fromA.getPeerId());
        assertFalse(fromA.getRequest().getStartStream().getTakeOver(), "only an admin may take over");
        assertTrue(fromA.getUnknownFields().hasField(500));
        b.send(request("1", info()));
        Envelope fromB = phone.await(Envelope.BodyCase.REQUEST);
        assertNotEquals(fromA.getRequestId(), fromB.getRequestId());

        phone.send(Envelope.newBuilder().setRequestId(fromB.getRequestId())
                .setResponse(Response.newBuilder().setDeviceInfo(DeviceInfo.newBuilder().setRamFreeBytes(5))));
        Envelope answerB = b.await(Envelope.BodyCase.RESPONSE);
        assertEquals("1", answerB.getRequestId());
        assertEquals(5, answerB.getResponse().getDeviceInfo().getRamFreeBytes());
        phone.send(Envelope.newBuilder().setRequestId(fromA.getRequestId())
                .setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        assertTrue(a.await(Envelope.BodyCase.RESPONSE).getResponse().hasOk());
        assertTrue(b.silentFor(200));

        // Role refusal: the phone never hears of it.
        b.send(request("2", Request.newBuilder().setStopStream(StopStream.getDefaultInstance())));
        assertEquals(ErrorCode.ERROR_CODE_FORBIDDEN, b.await(Envelope.BodyCase.RESPONSE).getResponse().getError().getCode());
        b.send(Envelope.newBuilder().setSignal(Signal.newBuilder().setOfferSdp("x")));
        assertTrue(phone.silentFor(200));

        TestSocket boss = browser(admin);
        boss.send(request("3", takeOver()));
        assertTrue(phone.await(Envelope.BodyCase.REQUEST).getRequest().getStartStream().getTakeOver());

        // Nobody answers this one.
        a.send(request("4", info()));
        phone.await(Envelope.BodyCase.REQUEST);
        Envelope late = a.await(e -> e.hasResponse(), 13);
        assertEquals("4", late.getRequestId());
        assertEquals(ErrorCode.ERROR_CODE_TIMEOUT, late.getResponse().getError().getCode());

        // The phone leaves with a request open, then a request while it is offline.
        a.send(request("5", info()));
        phone.await(Envelope.BodyCase.REQUEST);
        phone.close();
        assertEquals(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, a.await(Envelope.BodyCase.RESPONSE).getResponse().getError().getCode());
        assertFalse(b.await(Envelope.BodyCase.DEVICE_PRESENCE).getDevicePresence().getOnline());
        a.send(request("6", info()));
        assertEquals(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, a.await(Envelope.BodyCase.RESPONSE).getResponse().getError().getCode());
    }

    /** A camera with as many sizes as a phone with a long list has. */
    private static Camera camera(String id, Camera.Kind kind, boolean disconnected) {
        Camera.Builder camera = Camera.newBuilder().setCameraId(id).setLabel("Camera " + id).setKind(kind).setDisconnected(disconnected);
        for (int i = 1; i <= 100; i++) camera.addSizes(VideoSize.newBuilder().setWidth(16 * i).setHeight(9 * i).addFps(30));
        return camera.build();
    }

    @Test
    void severalCamerasPassBothWaysUnchangedAndAreRemembered() throws Exception {
        String token = phoneToken();
        TestSocket phone = socket("/ws/device/control?protocol=3", "Authorization", "Bearer " + token);
        phone.await(Envelope.BodyCase.SERVER_HELLO);
        TestSocket page = browser(addUser("op", "operator"));
        page.await(Envelope.BodyCase.SERVER_HELLO);
        DeviceHello hello = DeviceHello.newBuilder().setAppVersion("3.1.0")
                .setMultiCamera(MultiCamera.newBuilder().setMaxViewCameras(4).setMaxRecordings(3)).build();
        phone.send(Envelope.newBuilder().setDeviceHello(hello.toBuilder().setIcePublicKey(bytes(phoneKey))));
        assertEquals(hello, page.await(Envelope.BodyCase.DEVICE_HELLO).getDeviceHello());

        CameraView view = CameraView.newBuilder().addCameraIds("usb-1").addCameraIds("0").setLayout(ViewLayout.VIEW_LAYOUT_ONE_LARGE).build();
        CameraRecording recording = CameraRecording.newBuilder().setAudio(true)
                .setVideo(VideoConfig.newBuilder().setCameraId("0").setWidth(1920).setHeight(1080).setFps(30)).build();
        page.send(request("1", request(start("none").setView(view))));
        assertEquals(view, phone.await(Envelope.BodyCase.REQUEST).getRequest().getStartStream().getView());
        List<Request> commands = List.of(
                Request.newBuilder().setUpdateStream(UpdateStream.newBuilder().setView(view)).build(),
                Request.newBuilder().setStartRecording(StartRecording.newBuilder().addCameras(recording)
                        .addCameras(recording.toBuilder().setAudio(false))).build(),
                Request.newBuilder().setStopRecording(StopRecording.newBuilder().addCameraIds("usb-1")).build());
        for (Request command : commands) {
            page.send(request("c" + commands.indexOf(command), command.toBuilder()));
            assertEquals(command, phone.await(Envelope.BodyCase.REQUEST).getRequest());
        }

        CameraList.Builder cameras = CameraList.newBuilder().addCameras(camera("0", Camera.Kind.KIND_BUILT_IN, false));
        for (int i = 1; i <= 8; i++) cameras.addCameras(camera("usb-" + i, Camera.Kind.KIND_USB, i == 1));
        DeviceState state = DeviceState.newBuilder().setCameraList(cameras)
                .addCameraRecordings(CameraRecordingState.newBuilder().setCameraId("0").setState(RecordingState.newBuilder().setPhase(RecordingState.Phase.PHASE_ON)))
                .addCameraRecordings(CameraRecordingState.newBuilder().setCameraId("usb-1").setWaitingForCamera(true))
                .setStream(StreamState.newBuilder().setView(view).setReducedByPhone(true)
                        .addTiles(CameraTile.newBuilder().setCameraId("usb-1").setWidth(960).setHeight(720))
                        .addTiles(CameraTile.newBuilder().setCameraId("0").setX(960).setWidth(320).setHeight(180))).build();
        phone.send(Envelope.newBuilder().setDeviceState(state));
        assertEquals(state, page.await(Envelope.BodyCase.DEVICE_STATE).getDeviceState());

        phone.close();
        assertFalse(page.await(Envelope.BodyCase.DEVICE_PRESENCE).getDevicePresence().getOnline());
        server.close();
        startServer();
        ServerHello offline = browser(admin).await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
        assertEquals(hello, offline.getDeviceHello());
        assertEquals(state, offline.getDeviceState());
    }

    @Test
    void signalsPushesAndPeerDisconnected() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket a = browser(admin);
        TestSocket b = browser(admin);
        String peerA = a.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getPeerId();
        b.await(Envelope.BodyCase.SERVER_HELLO);

        a.send(Envelope.newBuilder().setPeerId("forged").setSignal(Signal.newBuilder().setOfferSdp("offer")));
        assertEquals(peerA, phone.await(Envelope.BodyCase.SIGNAL).getPeerId());
        phone.send(Envelope.newBuilder().setPeerId(peerA).setSignal(Signal.newBuilder().setAnswerSdp("answer")));
        assertEquals("answer", a.await(Envelope.BodyCase.SIGNAL).getSignal().getAnswerSdp());
        assertTrue(b.silentFor(200));

        phone.send(Envelope.newBuilder().setLinkProbe(LinkProbe.newBuilder().setId(7)));
        assertEquals(7, phone.await(Envelope.BodyCase.LINK_PROBE).getLinkProbe().getId());
        phone.send(Envelope.newBuilder().setTelemetry(Telemetry.newBuilder().setSentAtMs(9)));
        assertEquals(9, a.await(Envelope.BodyCase.TELEMETRY).getTelemetry().getSentAtMs());
        assertEquals(9, b.await(Envelope.BodyCase.TELEMETRY).getTelemetry().getSentAtMs());

        a.close();
        assertEquals(peerA, phone.await(Envelope.BodyCase.PEER_DISCONNECTED).getPeerId());

        // The phone still names an owner that is not connected, for example after a reconnect.
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(StreamState.newBuilder()
                .setPhase(StreamState.Phase.PHASE_LIVE).setOwnerPeerId("p-old"))));
        assertEquals("p-old", phone.await(Envelope.BodyCase.PEER_DISCONNECTED).getPeerId());

        TestSocket late = browser(admin);
        assertEquals(StreamState.Phase.PHASE_LIVE,
                late.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getDeviceState().getStream().getPhase());
    }

    @Test
    void replacedPhoneAndServerRestart() throws Exception {
        String token = phoneToken();
        TestSocket first = phone(token);
        TestSocket second = phone(token);
        assertEquals(4409, first.closeCode());
        TestSocket wrongVersion = browser(admin);
        wrongVersion.sendBytes(Envelope.newBuilder().setProtocolVersion(2).build().toByteArray());
        assertEquals(4426, wrongVersion.closeCode());

        TestSocket browser = browser(admin);
        browser.await(Envelope.BodyCase.SERVER_HELLO);
        server.close();
        assertEquals(1001, second.closeCode());
        startServer();

        browser = browser(admin);
        ServerHello offline = browser.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
        assertFalse(offline.getDeviceOnline());
        assertEquals("3.0.0", offline.getDeviceHello().getAppVersion(), "the last hello is remembered");
        phone(token);
        assertTrue(browser.await(Envelope.BodyCase.DEVICE_PRESENCE).getDevicePresence().getOnline());
        JsonNode rooms = post("/api/rooms/list", admin, Map.of()).body;
        assertEquals("r1", rooms.get(0).get("roomId").asText());
        assertTrue(rooms.get(0).get("devices").get(0).get("online").asBoolean());
        assertFalse(rooms.toString().contains("a1b2"), "browsers never get the Android ID");
    }

    @Test
    void rawTunnel() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(
                TunnelState.newBuilder().setTunnelId("usb-0").setName("Pixhawk"))));
        TestSocket serial = socket("/ws/device/tunnel?tunnelId=usb-0", "Authorization", "Bearer " + token);
        JsonNode tunnel = null;
        for (int i = 0; i < 50 && (tunnel == null || !tunnel.path("phoneConnected").asBoolean()); i++) {
            Thread.sleep(20);
            tunnel = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body.get(0);
        }
        assertEquals("Pixhawk", tunnel.get("name").asText());
        assertTrue(tunnel.get("phoneConnected").asBoolean());

        String base = "/ws/tunnel?token=" + tunnel.get("token").asText();
        TestSocket controller = socket(base + "&mode=control");
        TestSocket listener = socket("/ws/tunnel?mode=listen&token=" + tunnel.get("token").asText());
        for (int i = 0; i < 50; i++) {
            tunnel = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body.get(0);
            if (tunnel.get("controllers").asInt() + tunnel.get("listeners").asInt() == 2) break;
            Thread.sleep(20);
        }

        byte[] sent = new byte[8 * 1024 * 1024];
        new Random(1).nextBytes(sent);
        Thread writer = Thread.ofVirtual().start(() -> {
            for (int at = 0; at < sent.length; at += 32 * 1024) serial.sendBytes(Arrays.copyOfRange(sent, at, at + 32 * 1024));
        });
        ByteArrayOutputStream got = new ByteArrayOutputStream();
        while (got.size() < sent.length) got.writeBytes(controller.nextBytes());
        writer.join();
        assertArrayEquals(sent, got.toByteArray());
        assertTrue(listener.nextBytes().length > 0);

        controller.sendBytes(new byte[]{4, 5});
        assertArrayEquals(new byte[]{4, 5}, serial.nextBytes());

        assertEquals(4404, socket("/ws/tunnel?token=wrong&mode=control").closeCode());

        // Another user has another address, which ends with that user.
        String operator = addUser("op", "operator");
        String theirs = "/ws/tunnel?mode=listen&token="
                + post("/api/tunnels/list", operator, Map.of("deviceId", DEVICE)).body.get(0).get("token").asText();
        TestSocket theirTool = socket(theirs);
        Thread.sleep(200);
        assertEquals(200, postSealed("/api/admin/users/set-password", admin, Map.of("userId", "op", "password", "password-2")).status);
        assertEquals(4404, theirTool.closeCode());
        assertEquals(4404, socket(theirs).closeCode());
        controller.sendBytes(new byte[]{6});
        assertArrayEquals(new byte[]{6}, serial.nextBytes());
        assertEquals(4404, socket("/ws/device/tunnel?tunnelId=a.b", "Authorization", "Bearer " + token).closeCode());
    }

    /** The only tunnel in the list, as soon as it has this many controllers. */
    private JsonNode tunnelWith(int controllers) throws Exception {
        JsonNode tunnel = null;
        for (int i = 0; i < 100; i++) {
            tunnel = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body.path(0);
            if (tunnel.path("phoneConnected").asBoolean() && tunnel.path("controllers").asInt() == controllers) return tunnel;
            Thread.sleep(20);
        }
        return fail("not " + controllers + " controllers: " + tunnel);
    }

    private Http setPort(String cookie, String openTo) throws Exception {
        return post("/api/tunnels/set-port", cookie, Map.of("deviceId", DEVICE, "tunnelId", "usb-0", "openTo", openTo));
    }

    private static Socket program(int port) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(5000);
        return socket;
    }

    private static void sendDatagram(DatagramSocket from, int port, byte... data) throws Exception {
        from.send(new DatagramPacket(data, data.length, InetAddress.getLoopbackAddress(), port));
    }

    /** Connects a phone with a serial tunnel, whose bytes the result carries. */
    private TestSocket serialPhone(String token) throws Exception {
        phone(token).send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(
                TunnelState.newBuilder().setTunnelId("usb-0").setName("Pixhawk"))));
        return socket("/ws/device/tunnel?tunnelId=usb-0", "Authorization", "Bearer " + token);
    }

    @Test
    void aTcpProgramControlsOverThePort() throws Exception {
        TestSocket serial = serialPhone(phoneToken());
        JsonNode closed = tunnelWith(0);
        assertEquals("off", closed.get("portOpenTo").asText());
        assertEquals(0, closed.get("port").asInt());
        assertEquals(403, setPort(addUser("op", "operator"), "server").status);
        assertEquals(400, setPort(admin, "everybody").status);
        int port = setPort(admin, "server").body.get("port").asInt();

        try (Socket first = program(port)) {
            tunnelWith(1);  // reads at once, without sending
            serial.sendBytes(new byte[]{1, 2});
            assertArrayEquals(new byte[]{1, 2}, first.getInputStream().readNBytes(2));
            first.getOutputStream().write(new byte[]{3, 4});
            assertArrayEquals(new byte[]{3, 4}, serial.nextBytes());

            try (Socket scan = program(port); Socket page = program(port); Socket second = program(port)) {
                page.getOutputStream().write("POST / HTTP/1.1\r\n\r\nevil".getBytes(StandardCharsets.UTF_8));
                assertEquals(-1, page.getInputStream().read());
                first.getOutputStream().write(5);  // neither the silent one nor the web page took over
                assertArrayEquals(new byte[]{5}, serial.nextBytes());

                second.getOutputStream().write(6);
                assertArrayEquals(new byte[]{6}, serial.nextBytes());
                assertEquals(-1, first.getInputStream().read());

                byte[] sent = new byte[2 * 1024 * 1024];
                new Random(1).nextBytes(sent);
                Thread writer = Thread.ofVirtual().start(() -> {
                    for (int at = 0; at < sent.length; at += 32 * 1024) serial.sendBytes(Arrays.copyOfRange(sent, at, at + 32 * 1024));
                });
                assertArrayEquals(sent, second.getInputStream().readNBytes(sent.length));
                writer.join();

                assertEquals(200, setPort(admin, "off").status);
                assertEquals(-1, second.getInputStream().read());
                assertEquals(-1, scan.getInputStream().read());
            }
        }
        assertThrows(java.net.ConnectException.class, () -> program(port));
        assertEquals(port, tunnelWith(0).get("port").asInt(), "the number stays");
    }

    @Test
    void aUdpProgramControlsUntilAnotherConnects() throws Exception {
        TestSocket serial = serialPhone(phoneToken());
        tunnelWith(0);
        int port = setPort(admin, "server").body.get("port").asInt();
        try (DatagramSocket program = new DatagramSocket(); DatagramSocket other = new DatagramSocket()) {
            program.setSoTimeout(5000);
            sendDatagram(program, port, new byte[5000]);
            assertEquals(5000, serial.nextBytes().length);
            sendDatagram(other, port, (byte) 9);  // ignored while the first one is active
            sendDatagram(program, port, (byte) 1);
            assertArrayEquals(new byte[]{1}, serial.nextBytes());
            tunnelWith(1);

            byte[] sent = new byte[3000];
            new Random(1).nextBytes(sent);
            serial.sendBytes(sent);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            while (got.size() < sent.length) {
                DatagramPacket packet = new DatagramPacket(new byte[2000], 2000);
                program.receive(packet);
                assertTrue(packet.getLength() <= 1400);
                got.write(packet.getData(), 0, packet.getLength());
            }
            assertArrayEquals(sent, got.toByteArray());

            try (Socket tcp = program(port)) {
                tcp.getOutputStream().write(2);
                assertArrayEquals(new byte[]{2}, serial.nextBytes());
                sendDatagram(program, port, (byte) 3);
                Thread.sleep(200);
                tcp.getOutputStream().write(4);
                assertArrayEquals(new byte[]{4}, serial.nextBytes());
            }
            tunnelWith(0);
            sendDatagram(program, port, (byte) 5);
            assertArrayEquals(new byte[]{5}, serial.nextBytes());
        }
    }

    @Test
    void thePortSurvivesARestartAndAnotherProgramOnIt() throws Exception {
        String token = phoneToken();
        serialPhone(token);
        tunnelWith(0);
        assertEquals(409, setPort(admin, "network").status, "http.bind is this computer only");
        assertEquals("off", tunnelWith(0).get("portOpenTo").asText());
        int port = setPort(admin, "server").body.get("port").asInt();

        server.close();
        try (ServerSocket squatter = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            startServer();
            JsonNode tunnel = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body.get(0);
            assertEquals("server", tunnel.get("portOpenTo").asText());
            assertTrue(tunnel.get("portError").asText().contains("Port " + port));
            int another = setPort(admin, "server").body.get("port").asInt();
            assertNotEquals(port, another);
            program(another).close();
        }
        settings.put("http.bind", "0.0.0.0");
        server.close();
        startServer();
        JsonNode tunnel = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body.get(0);
        assertTrue(tunnel.get("portError").isNull());
        program(tunnel.get("port").asInt()).close();
        assertEquals(tunnel.get("port"), setPort(admin, "network").body.get("port"));
        program(tunnel.get("port").asInt()).close();

        assertEquals(200, post("/api/admin/devices/delete", admin, Map.of("deviceId", DEVICE)).status);
        boolean open = true;
        for (int i = 0; i < 100 && open; i++) {
            try (Socket ignored = program(tunnel.get("port").asInt())) {
                Thread.sleep(20);
            } catch (java.net.ConnectException e) {
                open = false;
            }
        }
        assertFalse(open, "the port closes with the phone");
    }

    /** The serial tool of the admin for the tunnel usb-0, once the server knows it. */
    private TestSocket serialTool(TestSocket phone) throws Exception {
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(
                TunnelState.newBuilder().setTunnelId("usb-0").setName("Pixhawk"))));
        JsonNode list = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body;
        for (int i = 0; i < 50 && list.isEmpty(); i++) {
            Thread.sleep(20);
            list = post("/api/tunnels/list", admin, Map.of("deviceId", DEVICE)).body;
        }
        return socket("/ws/tunnel?mode=control&token=" + list.get(0).get("token").asText());
    }

    private static TunnelSignal.Builder signal(String linkId, int number) {
        return TunnelSignal.newBuilder().setTunnelId("usb-0").setLinkId(linkId).setPathNumber(number);
    }

    private static Envelope.Builder askForUdp(String linkId, int number, TunnelTransport transport) {
        return Envelope.newBuilder().setTunnelSignal(signal(linkId, number)
                .setRequest(TunnelUdpRequest.newBuilder().setTransport(transport)));
    }

    @Test
    void aTunnelRunsOverUdpAndGoesOnOverAWebSocket() throws Exception {
        String token = phoneToken();
        TestSocket phone = socket("/ws/device/control?protocol=3", "Authorization", "Bearer " + token);
        Assumptions.assumeTrue(phone.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getSupportsUdpTunnels(),
                "the native library is missing");
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setIcePublicKey(bytes(phoneKey))));
        TestSocket tool = serialTool(phone);

        phone.send(askForUdp("link-1", 1, TunnelTransport.TUNNEL_TRANSPORT_UDP));
        TunnelSignal offer = phone.await(e -> e.getTunnelSignal().hasOffer(), 5).getTunnelSignal();
        assertEquals(1, offer.getPathNumber());
        IceServers ice = open(phoneKey, "ice for tunnel link-1 1", offer.getOffer().getSealedIceServers());
        assertTrue(ice.getServersList().stream().allMatch(s -> s.getUsername().isEmpty()), "direct only");

        BlockingQueue<byte[]> packets = new LinkedBlockingQueue<>();
        CompletableFuture<DataChannel> opened = new CompletableFuture<>();
        try (PeerConnection peer = PeerConnection.createPeer(PeerConnectionConfiguration.DEFAULT)) {
            peer.onLocalDescription.register((p, sdp, type) ->
                    phone.send(Envelope.newBuilder().setTunnelSignal(signal("link-1", 1).setAnswerSdp(sdp))));
            peer.onLocalCandidate.register((p, candidate, mid) -> phone.send(Envelope.newBuilder().setTunnelSignal(
                    signal("link-1", 1).setIceCandidate(IceCandidate.newBuilder().setCandidate(candidate).setSdpMid(mid)))));
            peer.onDataChannel.register((p, channel) -> {
                channel.onMessage.register(DataChannelCallback.Message.handleBinary((c, buffer) -> {
                    byte[] packet = new byte[buffer.remaining()];
                    buffer.get(packet);
                    packets.add(packet);
                }));
                opened.complete(channel);
            });
            peer.setRemoteDescription(offer.getOffer().getSdp(), SessionDescriptionType.OFFER);
            Thread candidates = Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        IceCandidate c = phone.await(e -> e.getTunnelSignal().hasIceCandidate(), 60).getTunnelSignal().getIceCandidate();
                        peer.addRemoteCandidate(c.getCandidate(), c.getSdpMid());
                    }
                } catch (Exception | AssertionError e) {
                    // The test is over.
                }
            });
            DataChannel channel = opened.get(10, TimeUnit.SECONDS);
            send(channel, packet(5, 42));
            assertEquals(5, awaitPacket(packets, 5).get(0), "hello");
            send(channel, packet(4, awaitPacket(packets, 3).getLong(1)));  // answers the ping, so the path works
            send(channel, packet(1, 0, 'h', 'i'));
            assertArrayEquals(new byte[]{'h', 'i'}, tool.nextBytes());
            tool.sendBytes(new byte[]{7});
            ByteBuffer down = awaitPacket(packets, 1);
            assertEquals(0, down.getLong(1));
            assertEquals(7, down.get(9));
            candidates.interrupt();
        }

        // UDP is gone. The WebSocket gets what was not confirmed, and the bytes go on where they stopped.
        TestSocket web = socket("/ws/device/tunnel?tunnelId=usb-0&linkId=link-1", "Authorization", "Bearer " + token);
        web.sendBytes(packet(5, 42));
        ByteBuffer again = null;
        while (again == null) {
            ByteBuffer got = ByteBuffer.wrap(web.nextBytes());
            if (got.get(0) == 3) web.sendBytes(packet(4, got.getLong(1)));
            if (got.get(0) == 1) again = got;
        }
        assertEquals(7, again.get(9));
        web.sendBytes(packet(1, 0, 'h', 'i', '!'));
        assertArrayEquals(new byte[]{'!'}, tool.nextBytes(), "only what is new");

        phone.send(Envelope.newBuilder().setTunnelSignal(signal("link-1", 1).setLinkClosed(TunnelLinkClosed.getDefaultInstance())));
        assertEquals(4408, web.closeCode());
    }

    private static byte[] packet(int type, long number, int... data) {
        ByteBuffer packet = ByteBuffer.allocate(9 + data.length).put((byte) type).putLong(number);
        for (int b : data) packet.put((byte) b);
        return packet.array();
    }

    private static void send(DataChannel channel, byte[] packet) {
        channel.sendMessage(ByteBuffer.allocateDirect(packet.length).put(packet).flip());
    }

    private static ByteBuffer awaitPacket(BlockingQueue<byte[]> packets, int type) throws Exception {
        while (true) {
            byte[] packet = packets.poll(5, TimeUnit.SECONDS);
            assertNotNull(packet, "no packet " + type);
            if (packet[0] == type) return ByteBuffer.wrap(packet);
        }
    }

    @Test
    void aTunnelThroughTurnNeedsATurnServer() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(askForUdp("link-1", 1, TunnelTransport.TUNNEL_TRANSPORT_UDP_TURN));
        TunnelSignal answer = phone.await(Envelope.BodyCase.TUNNEL_SIGNAL).getTunnelSignal();
        assertEquals("link-1", answer.getLinkId());
        assertTrue(answer.hasError());
    }

    /** The next request may come as soon as the client has the answer, before the server has done anything else. */
    @Test
    void aConnectionTakesTheNextRequestRightAfterAnAnswer() throws Exception {
        byte[] request = ("POST /api/auth/me HTTP/1.1\r\nHost: a\r\nCookie: " + admin + "\r\nContent-Length: 2\r\n\r\n{}")
                .getBytes(StandardCharsets.UTF_8);
        List<CompletableFuture<Void>> clients = new java.util.ArrayList<>();
        for (int c = 0; c < 8; c++) {
            clients.add(CompletableFuture.runAsync(() -> {
                try (Socket socket = new Socket("127.0.0.1", server.httpPort())) {
                    socket.setSoTimeout(5000);
                    socket.setTcpNoDelay(true);
                    byte[] buffer = new byte[4096];
                    for (int i = 0; i < 2000; i++) {
                        socket.getOutputStream().write(request);
                        String answer = "";
                        while (!answer.endsWith("}")) {
                            int n = socket.getInputStream().read(buffer);
                            if (n < 0) throw new AssertionError("closed at request " + i);
                            answer += new String(buffer, 0, n, StandardCharsets.UTF_8);
                        }
                        assertTrue(answer.startsWith("HTTP/1.1 200"), answer);
                    }
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, task -> Thread.ofPlatform().start(task)));
        }
        for (CompletableFuture<Void> client : clients) client.get(60, TimeUnit.SECONDS);
    }

    @Test
    void endingALoginClosesItsSockets() throws Exception {
        String operator = addUser("op", "operator");
        phone(phoneToken());
        TestSocket mine = browser(admin);
        TestSocket theirs = browser(operator);
        mine.await(Envelope.BodyCase.SERVER_HELLO);
        theirs.await(Envelope.BodyCase.SERVER_HELLO);

        assertEquals(403, post("/api/admin/users/list", operator, Map.of()).status);
        JsonNode connections = post("/api/admin/connections/list", admin, Map.of()).body;
        assertEquals(2, connections.get(0).get("browsers").size());

        assertEquals(200, post("/api/admin/users/delete", admin, Map.of("userId", "op")).status);
        assertEquals(4401, theirs.closeCode());
        assertEquals(401, post("/api/auth/me", operator, Map.of()).status);
        assertEquals(409, post("/api/admin/users/delete", admin, Map.of("userId", "admin")).status);

        assertEquals("admin", post("/api/auth/me", admin, Map.of()).body.get("role").asText());
        assertEquals(200, post("/api/auth/logout", admin, Map.of()).status);
        assertEquals(4401, mine.closeCode());
        assertEquals(4401, browser(admin).closeCode());
    }

    @Test
    void removedDeviceIsToldToLogIn() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket browser = browser(admin);
        browser.await(Envelope.BodyCase.SERVER_HELLO);
        assertEquals(200, post("/api/admin/devices/delete", admin, Map.of("deviceId", DEVICE)).status);
        assertEquals(4401, phone.closeCode());
        assertEquals(4404, browser.closeCode());
        assertEquals(4404, browser(admin).closeCode());
    }

    @Test
    void refusesAnUpgradeWithABrokenQuery() throws Exception {
        try (Socket raw = new Socket("127.0.0.1", server.httpPort())) {
            raw.setSoTimeout(5000);
            raw.getOutputStream().write(("GET /ws/browser/control?deviceId=%zz HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\n"
                    + "Upgrade: websocket\r\nContent-Length: 1\r\n\r\na").getBytes(StandardCharsets.US_ASCII));
            assertEquals("HTTP/1.1 400 Bad Request", new BufferedReader(new InputStreamReader(raw.getInputStream())).readLine());
        }
    }

    @Test
    void refusesOtherSitesAndGuessing() throws Exception {
        assertEquals(403, post("/api/auth/me", admin, Map.of(), "Origin", "https://evil.example").status);
        assertThrows(Exception.class, () -> socket("/ws/browser/control?protocol=3&deviceId=" + DEVICE, "Cookie", admin, "Origin", "https://evil.example"));
        int status = 0;
        for (int i = 0; i < 11; i++) {
            status = postSealed("/api/auth/login", null, Map.of("userId", "admin", "password", "guess")).status;
        }
        assertEquals(429, status);
        assertEquals(404, post("/api/nothing", admin, Map.of()).status);
    }

    @Test
    void aViewerCanSendThePhoneNothingButAPlainQuestion() throws Exception {
        String viewer = addUser("view", "viewer");
        TestSocket phone = phone(phoneToken());
        TestSocket page = browser(viewer);
        page.await(Envelope.BodyCase.SERVER_HELLO);
        UnknownFieldSet padding = UnknownFieldSet.newBuilder().addField(500, UnknownFieldSet.Field.newBuilder()
                .addLengthDelimited(ByteString.copyFrom(new byte[60_000])).build()).build();
        page.send(request("1", info().setUnknownFields(padding)));
        assertTrue(phone.await(Envelope.BodyCase.REQUEST).getSerializedSize() < 100);
        page.send(request("2", info().setUnknownFields(padding)).setUnknownFields(padding));
        page.closeCode();
        assertEquals(Envelope.BodyCase.PEER_DISCONNECTED, Envelope.parseFrom(phone.nextBytes()).getBodyCase(),
                "too large, so the phone sees only that the browser left");
    }

    @Test
    void aRunningStreamIsRememberedAtOnce() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(
                StreamState.newBuilder().setPhase(StreamState.Phase.PHASE_LIVE))));
        // Read past the server, as after a crash, when it had no chance to save anything more.
        StreamState.Phase saved = null;
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data/ussoi.db"))) {
            for (int i = 0; i < 100 && saved != StreamState.Phase.PHASE_LIVE; i++) {
                Thread.sleep(20);
                try (ResultSet row = db.createStatement().executeQuery("SELECT last_state FROM devices")) {
                    byte[] state = row.next() ? row.getBytes(1) : null;
                    if (state != null) saved = DeviceState.parseFrom(state).getStream().getPhase();
                }
            }
        }
        assertEquals(StreamState.Phase.PHASE_LIVE, saved);
    }

    @Test
    void aClientThatDoesNotWaitForAnswersIsClosed() throws Exception {
        try (Socket raw = new Socket("127.0.0.1", server.httpPort())) {
            raw.setSoTimeout(5000);
            byte[] requests = "GET / HTTP/1.1\r\nHost: x\r\n\r\n".repeat(1000).getBytes(StandardCharsets.US_ASCII);
            int answers = 0;
            try {
                raw.getOutputStream().write(requests);
                BufferedReader in = new BufferedReader(new InputStreamReader(raw.getInputStream()));
                for (String line = in.readLine(); line != null; line = in.readLine()) if (line.startsWith("HTTP/1.1")) answers++;
            } catch (SocketException reset) {
                // closed while it was still sending
            }
            assertTrue(answers <= 1, answers + " answers");
        }
        assertEquals("admin", post("/api/auth/me", admin, Map.of()).body.get("role").asText());
    }

    @Test
    void telemetryAndCommandsAreLoggedForAdmins() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket page = browser(admin);
        page.send(request("1", Request.newBuilder().setStartStream(start("none")
                .setMode(StreamMode.STREAM_MODE_WEBRTC).setVideo(VideoConfig.newBuilder().setCameraId("0").setWidth(1280).setHeight(720).setFps(30)))));
        page.send(request("2", Request.newBuilder().setStopStream(StopStream.getDefaultInstance())));
        page.send(request("3", info()));
        for (int i = 0; i < 3; i++) {
            Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
            Response.Builder answer = asked.getRequest().hasStartStream()
                    ? Response.newBuilder().setError(ussoi.v1.Error.newBuilder().setMessage("The camera is in use."))
                    : asked.getRequest().hasGetDeviceInfo() ? Response.newBuilder().setDeviceInfo(DeviceInfo.getDefaultInstance())
                    : Response.newBuilder().setOk(Ok.getDefaultInstance());
            phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(answer));
            page.await(Envelope.BodyCase.RESPONSE);
        }
        for (int i = 0; i < 5; i++) {
            phone.send(Envelope.newBuilder().setTelemetry(Telemetry.newBuilder().setBatteryPercent(80 + i)
                    .setLocation(Location.newBuilder().setLatitude(1.5).setLongitude(2.5))));
            page.await(Envelope.BodyCase.TELEMETRY);
        }

        Map<String, Object> all = Map.of("deviceId", DEVICE, "from", 0, "to", Long.MAX_VALUE);
        JsonNode commands = post("/api/admin/commands/list", admin, all).body;
        assertEquals(2, commands.size());
        assertEquals("stop_stream", commands.get(0).get("command").asText());
        assertEquals("ok", commands.get(0).get("result").asText());
        assertEquals("WebRTC, camera 0, 1280x720, 30 fps, no TURN", commands.get(1).get("detail").asText());
        assertEquals("The camera is in use.", commands.get(1).get("result").asText());
        assertEquals("admin", commands.get(1).get("userId").asText());
        JsonNode readings = post("/api/admin/telemetry/list", admin, all).body;
        assertEquals(1, readings.size(), "at most one a second");
        assertEquals(80, readings.get(0).get("batteryPercent").asInt());
        assertEquals(2.5, readings.get(0).get("longitude").asDouble());
        assertFalse(readings.get(0).has("wifiSignalDbm"));

        JsonNode path = post("/api/admin/telemetry/locations", admin, all).body;
        assertEquals(1, path.get("locations").size());
        assertEquals(readings.get(0).get("timestamp").asLong(), path.get("locations").get(0).get(0).asLong());
        assertEquals(2.5, path.get("locations").get(0).get(3).asDouble());
        assertTrue(path.get("locations").get(0).get(5).isNull(), "no speed");
        assertEquals(readings.get(0).get("timestamp").asLong() + 1, path.get("nextFrom").asLong());
        assertFalse(path.get("hasMore").asBoolean());

        String operator = addUser("op", "operator");
        assertEquals(403, post("/api/admin/telemetry/list", operator, all).status);
        assertEquals(403, post("/api/admin/telemetry/locations", operator, all).status);
        assertEquals(400, post("/api/admin/telemetry/list", admin, Map.of("deviceId", DEVICE, "from", 5, "to", 5)).status);
        assertEquals(400, post("/api/admin/settings/update-logging", admin, Map.of("telemetryEnabled", true, "retentionDays", 0)).status);
        assertEquals(200, post("/api/admin/settings/update-logging", admin, Map.of("telemetryEnabled", false, "retentionDays", 30)).status);
        Thread.sleep(1100);
        phone.send(Envelope.newBuilder().setTelemetry(Telemetry.getDefaultInstance()));
        page.await(Envelope.BodyCase.TELEMETRY);
        assertEquals(1, post("/api/admin/telemetry/list", admin, all).body.size());
    }

    private Http addTurn(String cookie, String name, String url, String username, String password) throws Exception {
        return postSealed("/api/admin/turn-servers/create", cookie, Map.of("servers", List.of(Map.of("name", name, "urls", List.of(url.split(" ")), "username", username, "password", password))));
    }

    @Test
    void onlyAdminsManageTurnServersAndOperatorsSeeTheirNames() throws Exception {
        settings.put("ice.turn.urls", "turn:config.example.com:3478,turns:config.example.com:5349");
        settings.put("ice.turn.secret", "config-secret");
        server.close();
        startServer();
        String operator = addUser("op", "operator");
        String viewer = addUser("view", "viewer");
        TestSocket phone = phone(phoneToken());
        TestSocket page = browser(operator);
        TestSocket watcher = browser(viewer);
        assertEquals(List.of(TurnServer.newBuilder().setId("config").setName("Config file").build()),
                page.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getTurnServersList());
        assertEquals(0, watcher.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getTurnServersCount());

        Map<String, Object> turn = Map.of("servers", List.of(Map.of("name", "Home", "urls", List.of("turn.example.com:3478"), "username", "joe", "password", "relay-password")));
        assertEquals(400, post("/api/admin/turn-servers/create", admin, turn).status, "only encrypted");
        for (String cookie : new String[]{operator, viewer}) {
            assertEquals(403, addTurn(cookie, "Mine", "turn:mine", "", "x").status);
            assertEquals(403, post("/api/admin/turn-servers/delete", cookie, Map.of("id", 1)).status);
            assertEquals(403, post("/api/admin/settings/get", cookie, Map.of()).status);
        }
        assertEquals(400, addTurn(admin, "A", "turn:a/b", "", "x").status, "not an address");
        assertEquals(400, addTurn(admin, "A", "turn:a turn:b/c", "", "x").status, "every address is checked");
        assertEquals(400, addTurn(admin, "A", "stun:a?transport=udp", "", "x").status, "no such STUN address");
        assertEquals(400, postSealed("/api/admin/turn-servers/create", admin, Map.of("servers", List.of(
                Map.of("name", "Fine", "urls", List.of("stun:a")), Map.of("name", "No login", "urls", List.of("turn:a"))))).status, "all or none");
        assertEquals(409, postSealed("/api/admin/turn-servers/create", admin, Map.of("servers", List.of(
                Map.of("name", "Same", "urls", List.of("stun:a")), Map.of("name", "same", "urls", List.of("stun:b"))))).status);
        assertEquals(400, addTurn(admin, "A", "turn:host:99999", "", "x").status);
        assertEquals(400, addTurn(admin, " ", "turn:host", "", "x").status);
        assertEquals(400, addTurn(admin, "x".repeat(33), "turn:host", "", "x").status);
        assertEquals(200, postSealed("/api/admin/turn-servers/create", admin, turn).status);
        for (String taken : List.of("hOME", "config FILE", "Automatic", "none")) {
            assertEquals(409, addTurn(admin, taken, "turn:host", "", "x").status, taken);
        }
        ServerHello hello = page.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
        assertEquals(List.of("Config file", "Home"), hello.getTurnServersList().stream().map(TurnServer::getName).toList());
        assertEquals(0, watcher.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getTurnServersCount());
        assertTrue(phone.silentFor(200), "the phone need not know");
        assertEquals(200, addTurn(admin, "Office", "turns:[::1]:5349?transport=tcp turn:office:80?transport=tcp office:3478", "", "office-secret").status);

        JsonNode shown = post("/api/admin/settings/get", admin, Map.of()).body;
        JsonNode turns = shown.get("turnServers");
        assertEquals(3, turns.size());
        assertEquals("{\"id\":null,\"name\":\"Config file\",\"sharedSecret\":true,"
                + "\"urls\":[\"turn:config.example.com:3478\",\"turns:config.example.com:5349\"]}", turns.get(0).toString());
        assertFalse(turns.get(1).get("sharedSecret").asBoolean());
        assertTrue(turns.get(2).get("sharedSecret").asBoolean());
        assertEquals("[\"turns:[::1]:5349?transport=tcp\",\"turn:office:80?transport=tcp\",\"turn:office:3478\"]", turns.get(2).get("urls").toString());
        for (String secret : List.of("joe", "relay-password", "office-secret", "config-secret")) assertFalse(shown.toString().contains(secret));

        for (int i = 3; i <= 5; i++) assertEquals(200, addTurn(admin, "T" + i, "turn:host", "", "x").status);
        assertEquals("There can be at most 5 TURN servers.", addTurn(admin, "T6", "turn:host", "", "x").body.get("error").asText());

        server.close();
        startServer();
        TestSocket again = browser(operator);
        assertEquals(6, again.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getTurnServersCount());
        long id = turns.get(1).get("id").asLong();
        assertEquals(200, post("/api/admin/turn-servers/delete", admin, Map.of("id", id)).status);
        assertEquals(5, again.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getTurnServersCount());
        assertEquals(404, post("/api/admin/turn-servers/delete", admin, Map.of("id", id)).status);
        for (TestSocket peer : List.of(phone, page, watcher, again)) assertFalse(peer.received("example.com"));
    }

    @Test
    void credentialsTravelOnlySealedAndOnlyForTheirStream() throws Exception {
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        PrintStream console = System.out;
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            settings.put("ice.turn.urls", "turn:config.example.com");
            settings.put("ice.turn.secret", "config-secret");
            server.close();
            startServer();
            assertEquals(200, addTurn(admin, "Home", "turn:home.example.com", "joe-user", "relay-password").status);
            assertEquals(200, addTurn(admin, "Office", "turn:office.example.com", "", "office-secret").status);
            TestSocket phone = phone(phoneToken());
            TestSocket page = browser(addUser("op", "operator"));
            TestSocket viewer = browser(addUser("view", "viewer"));
            ServerHello hello = page.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
            String home = hello.getTurnServers(1).getId();
            String office = hello.getTurnServers(2).getId();

            assertEquals(4, startStream(page, phone, "1", "auto").size());
            assertEquals(1, startStream(page, phone, "2", "none").size());
            assertEquals("turn:config.example.com?transport=udp", startStream(page, phone, "3", "config").get(1).getUrls(0));
            IceServer fixed = startStream(page, phone, "4", home).get(1);
            assertEquals("joe-user relay-password", fixed.getUsername() + " " + fixed.getCredential());
            IceServer timed = startStream(page, phone, "5", office).get(1);
            assertTrue(timed.getUsername().endsWith(":" + hello.getPeerId()));
            assertNotEquals("office-secret", timed.getCredential());

            assertEquals(ErrorCode.ERROR_CODE_FORBIDDEN, refused(viewer, "6", request(start(home))).getCode());
            assertEquals(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, refused(page, "7", request(start(""))).getCode());
            assertEquals(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, refused(page, "8", request(start("Home"))).getCode());
            assertEquals(ErrorCode.ERROR_CODE_NOT_FOUND, refused(page, "9", request(start("999"))).getCode());
            for (byte[] bad : new byte[][]{{}, new byte[1216]}) {
                assertEquals("This page is out of date. Reload it.",
                        refused(page, "10", request(start("auto").setIcePublicKey(ByteString.copyFrom(bad)))).getMessage());
            }
            assertEquals(200, post("/api/admin/turn-servers/delete", admin, Map.of("id", Long.parseLong(home))).status);
            assertEquals(ErrorCode.ERROR_CODE_NOT_FOUND, refused(page, "11", request(start(home))).getCode());
            assertTrue(phone.silentFor(200), "the phone hears of none of these");

            // An Ok to anything else carries nothing.
            page.send(request("12", Request.newBuilder().setStopStream(StopStream.getDefaultInstance())));
            phone.send(Envelope.newBuilder().setRequestId(phone.await(Envelope.BodyCase.REQUEST).getRequestId())
                    .setResponse(Response.newBuilder().setOk(Ok.newBuilder().setSealedIceServers(ByteString.copyFromUtf8("forged")))));
            assertTrue(page.await(Envelope.BodyCase.RESPONSE).getResponse().getOk().getSealedIceServers().isEmpty());

            JsonNode commands = post("/api/admin/commands/list", admin, Map.of("deviceId", DEVICE, "from", 0, "to", Long.MAX_VALUE)).body;
            assertTrue(commands.toString().contains("TURN Office"));
            StringBuilder stored = new StringBuilder(commands.toString());
            try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data/ussoi.db"));
                 ResultSet row = db.createStatement().executeQuery("SELECT message || coalesce(detail,'') || coalesce(result,'') FROM events")) {
                while (row.next()) stored.append(row.getString(1)).append('\n');
            }
            assertTrue(stored.toString().contains("added TURN server Home") && stored.toString().contains("removed TURN server Home"));
            String log = printed.toString(StandardCharsets.UTF_8);
            assertTrue(log.contains("start_stream"), "the log is captured");
            for (String secret : List.of("joe-user", "relay-password", "office-secret", "config-secret", "example.com",
                    timed.getUsername(), timed.getCredential())) {
                assertFalse(stored.toString().contains(secret), secret);
                assertFalse(log.contains(secret), secret);
                for (TestSocket peer : List.of(phone, page, viewer)) assertFalse(peer.received(secret), secret);
            }
        } finally {
            System.setOut(console);
        }
    }

    @Test
    void theKeyOfThePhoneIsNewForEachConnectionAndStaysOnTheServer() throws Exception {
        String token = phoneToken();
        TestSocket page = browser(admin);
        phone(token);
        assertTrue(page.await(Envelope.BodyCase.DEVICE_HELLO).getDeviceHello().getIcePublicKey().isEmpty());
        assertTrue(browser(admin).await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getDeviceHello().getIcePublicKey().isEmpty());

        TestSocket phone = socket("/ws/device/control?protocol=3", "Authorization", "Bearer " + token);
        phone.await(Envelope.BodyCase.SERVER_HELLO);
        assertEquals("The phone is still connecting. Try again.", refused(page, "1", request(start("auto"))).getMessage());

        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setIcePublicKey(ByteString.copyFrom(new byte[1216]))));
        page.await(Envelope.BodyCase.DEVICE_HELLO);
        for (int i = 0; i < 10; i++) {  // more than may wait, so none was left waiting
            assertEquals(ErrorCode.ERROR_CODE_INTERNAL, refused(page, "2", request(start("auto"))).getCode());
        }
        assertTrue(phone.silentFor(200));

        server.close();
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("data/ussoi.db"));
             ResultSet row = db.createStatement().executeQuery("SELECT last_hello FROM devices")) {
            assertTrue(row.next());
            assertTrue(DeviceHello.parseFrom(row.getBytes(1)).getIcePublicKey().isEmpty());
        }
    }

    @Test
    void usersReachOnlyTheirRooms() throws Exception {
        String add = "/api/rooms/create";
        assertEquals(409, postSealed(add, admin, Map.of("roomId", "r1", "roomName", "New", "password", "room-password")).status);
        assertEquals(409, postSealed(add, admin, Map.of("roomId", "r2", "roomName", "FIELD", "password", "room-password")).status);
        assertEquals(200, postSealed(add, admin, Map.of("roomId", "r2", "roomName", "Second", "password", "room-password")).status);
        JsonNode rooms = post("/api/rooms/list", admin, Map.of()).body;
        String field = rooms.get(0).get("roomKey").asText();
        String second = rooms.get(1).get("roomKey").asText();
        TestSocket phone = phone(phoneToken());

        String users = "/api/admin/users/create";
        Map<String, Object> joe = new HashMap<>(Map.of("userId", "joe", "name", "Joe", "password", "password-joe", "role", "operator"));
        assertEquals(400, postSealed(users, admin, joe).status, "the rooms must be said");
        joe.putAll(Map.of("allRooms", false, "roomKeys", List.of(second, "unknown")));
        assertEquals(200, postSealed(users, admin, joe).status);
        String cookie = login("joe", "password-joe");
        JsonNode seen = post("/api/rooms/list", cookie, Map.of()).body;
        assertEquals(1, seen.size());
        assertEquals("Second", seen.get(0).get("roomName").asText());
        assertEquals(4404, browser(cookie).closeCode());
        assertEquals(404, post("/api/tunnels/list", cookie, Map.of("deviceId", DEVICE)).status);
        assertEquals(403, post("/api/rooms/delete", cookie, Map.of("roomKey", second)).status, "only admins, also in the own room");
        assertEquals(403, postSealed(add, cookie, Map.of("roomId", "r3", "roomName", "Own", "password", "room-password")).status);
        String change = "/api/admin/users/set-rooms";
        assertEquals(403, post(change, cookie, Map.of("userId", "joe", "allRooms", true)).status);

        // Given at once, and taken away at once, with the open page and the serial address.
        assertEquals(200, post(change, admin, Map.of("userId", "joe", "allRooms", false, "roomKeys", List.of(field))).status);
        TestSocket page = browser(cookie);
        page.await(Envelope.BodyCase.SERVER_HELLO);
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(TunnelState.newBuilder().setTunnelId("usb-0").setName("USB"))));
        page.await(Envelope.BodyCase.DEVICE_STATE);
        JsonNode tunnels = post("/api/tunnels/list", cookie, Map.of("deviceId", DEVICE)).body;
        for (int i = 0; i < 20 && tunnels.isEmpty(); i++) {
            Thread.sleep(50);
            tunnels = post("/api/tunnels/list", cookie, Map.of("deviceId", DEVICE)).body;
        }
        String serial = "/ws/tunnel?mode=listen&token=" + tunnels.get(0).get("token").asText();
        TestSocket tool = socket(serial);
        Thread.sleep(200);
        assertEquals(200, post(change, admin, Map.of("userId", "joe", "allRooms", false, "roomKeys", List.of())).status);
        assertEquals(1012, page.closeCode());
        assertEquals(4404, tool.closeCode());
        assertEquals(4404, browser(cookie).closeCode());
        assertEquals(4404, socket(serial).closeCode());
        assertEquals(0, post("/api/rooms/list", cookie, Map.of()).body.size());

        JsonNode list = post("/api/admin/users/list", admin, Map.of()).body;
        assertTrue(list.get(0).get("allRooms").asBoolean());
        assertFalse(list.get(1).get("allRooms").asBoolean());
    }

    private Http loginWith(String code) throws Exception {
        return postSealed("/api/auth/login", null, Map.of("userId", "admin", "password", adminPassword, "code", code));
    }

    private static String codeIn(int steps) {
        return Totp.code(Totp.decode(SECRET), System.currentTimeMillis() / 30_000 + steps);
    }

    private static final String SECRET = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";

    @Test
    void twoStepLoginNeedsAFreshCode() throws Exception {
        String other = login("admin", adminPassword);
        Map<String, String> wanted = Map.of("password", adminPassword, "secret", SECRET, "code", codeIn(-1));
        assertEquals(403, postSealed("/api/admin/two-step/enable", addUser("op", "operator"), wanted).status);
        assertEquals(403, postSealed("/api/admin/two-step/enable", admin, Map.of("password", "wrong", "secret", SECRET, "code", codeIn(0))).status);
        assertEquals(400, postSealed("/api/admin/two-step/enable", admin, Map.of("password", adminPassword, "secret", SECRET, "code", "12")).status);
        assertEquals(200, postSealed("/api/admin/two-step/enable", admin, wanted).status);
        assertEquals(401, post("/api/auth/me", other, Map.of()).status, "it needed only the password");
        assertEquals(200, post("/api/auth/me", admin, Map.of()).status);

        Http asked = loginWith("");
        assertTrue(asked.body.get("needsCode").asBoolean());
        assertNull(asked.cookie);
        assertEquals(401, loginWith("000").status);
        assertEquals(401, loginWith(wanted.get("code")).status, "used for switching it on");
        String code = codeIn(0);
        Http in = loginWith(code);
        assertEquals(200, in.status);
        assertNotNull(in.cookie);
        assertEquals(401, loginWith(code).status, "used once");

        JsonNode me = post("/api/admin/users/list", admin, Map.of()).body.get(0);
        assertTrue(me.get("twoStep").asBoolean());
        server.close();
        settings.put("login.twoStepOff", "admin");
        startServer();
        login("admin", adminPassword);
    }

    @Test
    void whatARuleNoticesIsKeptForThoseWhoMaySeeThePhone() throws Exception {
        TestSocket phone = phone(phoneToken());
        String viewer = addUser("eve", "viewer");
        TestSocket page = browser(viewer);
        page.await(Envelope.BodyCase.SERVER_HELLO);
        long at = System.currentTimeMillis() - 60_000;
        phone.send(Envelope.newBuilder().setDeviceEvent(DeviceEvent.newBuilder().setTimestampMs(at).setComponent("events")
                .setMessage("The phone moved.").setTrigger(EventTrigger.EVENT_TRIGGER_MOVED)));
        assertEquals(EventTrigger.EVENT_TRIGGER_MOVED, page.await(Envelope.BodyCase.DEVICE_EVENT).getDeviceEvent().getTrigger());
        JsonNode list = post("/api/alerts/list", viewer, Map.of("deviceId", DEVICE)).body;
        assertEquals(1, list.size());
        assertEquals("The phone moved.", list.get(0).get("message").asText());
        assertEquals(at, list.get(0).get("timestamp").asLong());
        assertEquals(404, post("/api/alerts/list", viewer, Map.of("deviceId", "other")).status);

        Request.Builder rule = Request.newBuilder().setSaveEventRule(SaveEventRule.newBuilder()
                .setRule(EventRule.newBuilder().setRuleId("a").setTrigger(EventTrigger.EVENT_TRIGGER_MOVED)));
        assertEquals(ussoi.v1.ErrorCode.ERROR_CODE_FORBIDDEN, refused(page, "r", rule).getCode());

        assertEquals(400, post("/api/alerts/subscribe", viewer, Map.of("endpoint", "https://127.0.0.1/x", "publicKey", "x", "auth", "x")).status);
        assertEquals(65, Base64.getUrlDecoder().decode(post("/api/alerts/push-key", viewer, Map.of()).body.get("publicKey").asText()).length);
    }

    @Test
    void adminsSeeWhatUsersDid() throws Exception {
        String operator = addUser("op", "operator");
        assertEquals(403, post("/api/admin/activity/list", operator, Map.of()).status);
        assertEquals(200, post("/api/auth/logout", operator, Map.of()).status);
        JsonNode all = post("/api/admin/activity/list", admin, Map.of()).body;
        assertEquals("logged out", all.get(0).get("message").asText());
        assertEquals("op", all.get(0).get("userId").asText());
        for (JsonNode one : post("/api/admin/activity/list", admin, Map.of("userId", "op", "beforeId", all.get(0).get("id").asLong())).body) {
            assertEquals("op", one.get("userId").asText());
        }
    }

    private static final List<String> LOOK_TOOLS = List.of("get_guide", "get_status", "get_alerts", "wait_for_alert",
            "get_history", "get_route", "get_device", "get_cameras", "get_commands");

    private Http mcp(String link, String method, Object params, String... headers) throws Exception {
        return post(link, null, Map.of("jsonrpc", "2.0", "id", 7, "method", method, "params", params), headers);
    }

    private JsonNode tool(String link, String name, Map<String, ?> arguments) throws Exception {
        return mcp(link, "tools/call", Map.of("name", name, "arguments", arguments)).body.get("result");
    }

    private static List<String> names(Http tools) {
        return StreamSupport.stream(tools.body.get("result").get("tools").spliterator(), false).map(t -> t.get("name").asText()).toList();
    }

    @Test
    void anAgentUsesThePhoneThroughItsLink() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setEventRules(ussoi.v1.EventRules.newBuilder()
                .addRules(EventRule.newBuilder().setRuleId("low").setTrigger(EventTrigger.EVENT_TRIGGER_BATTERY_LOW).setThreshold(20).setEnabled(true)))));
        phone.send(Envelope.newBuilder().setTelemetry(Telemetry.newBuilder().setBatteryPercent(55)));
        String operator = addUser("op", "operator");
        assertEquals(403, post("/api/admin/mcp/list", operator, Map.of()).status);
        assertEquals(403, post("/api/admin/mcp/create", operator, Map.of("deviceId", DEVICE, "canControl", true)).status);
        assertEquals(409, post("/api/admin/mcp/create", admin, Map.of("deviceId", "nobody", "canControl", true)).status);
        assertEquals(200, post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", false)).status);
        assertEquals(409, post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true)).status);
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();

        JsonNode hello = mcp(link, "initialize", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of())).body;
        assertEquals(7, hello.get("id").asInt());
        assertEquals("2025-06-18", hello.get("result").get("protocolVersion").asText());
        assertEquals("2025-11-25", mcp(link, "initialize", Map.of("protocolVersion", "2099-01-01")).body.get("result").get("protocolVersion").asText());
        HttpRequest note = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.httpPort() + link))
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")).build();
        HttpResponse<String> accepted = client.send(note, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, accepted.statusCode());
        assertEquals("", accepted.body());
        assertEquals(400, mcp(link, "server/discover", Map.of(), "MCP-Protocol-Version", "2026-07-28").status);
        assertEquals(-32601, mcp(link, "nothing", Map.of()).body.get("error").get("code").asInt());
        assertEquals(403, mcp(link, "ping", Map.of(), "Origin", "https://evil.example").status);
        assertEquals(404, mcp("/mcp/wrong", "ping", Map.of()).status);

        assertEquals(LOOK_TOOLS, names(mcp(link, "tools/list", Map.of())));
        JsonNode status = JSON.readTree(tool(link, "get_status", Map.of()).get("content").get(0).get("text").asText());
        assertTrue(status.get("online").asBoolean());
        assertEquals(55, status.get("reading").get("battery_percent").asInt());
        assertEquals(20, status.get("events").get(0).get("limit_percent").asInt());
        assertEquals(-32602, mcp(link, "tools/call", Map.of("name", "stop_sos")).body.get("error").get("code").asInt());

        assertEquals(200, post("/api/admin/mcp/update", admin, Map.of("deviceId", DEVICE, "enabled", true, "canControl", true)).status);
        assertEquals(22, names(mcp(link, "tools/list", Map.of())).size());
        assertTrue(tool(link, "start_sos", Map.of()).get("isError").asBoolean());
        var answer = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return tool(link, "set_event", Map.of("event_id", "low", "on", false));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertFalse(asked.getRequest().getSaveEventRule().getRule().getEnabled());
        assertEquals(20, asked.getRequest().getSaveEventRule().getRule().getThreshold());
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        assertEquals("The event is off.", answer.get(5, TimeUnit.SECONDS).get("content").get(0).get("text").asText());
        assertEquals("AI agent of admin", post("/api/admin/activity/list", admin, Map.of()).body.get(0).get("userId").asText());

        assertEquals(200, post("/api/admin/mcp/update", admin, Map.of("deviceId", DEVICE, "enabled", false, "canControl", true)).status);
        assertEquals(404, mcp(link, "ping", Map.of()).status);
        assertEquals(200, post("/api/admin/mcp/delete", admin, Map.of("deviceId", DEVICE)).status);
        assertEquals(0, post("/api/admin/mcp/list", admin, Map.of()).body.get("links").size());
    }

    @Test
    void aSharedLinkReachesOnlyTheChosenPhones() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.getDefaultInstance()));
        assertEquals(400, post("/api/admin/mcp/create-shared", admin, Map.of("canControl", true)).status);
        assertEquals(403, post("/api/admin/mcp/create-shared", addUser("op", "operator"), Map.of("deviceIds", List.of(DEVICE), "canControl", true)).status);
        assertEquals(200, post("/api/admin/mcp/create-shared", admin, Map.of("deviceIds", List.of(DEVICE, "gone"), "canControl", false)).status);
        assertEquals(409, post("/api/admin/mcp/create-shared", admin, Map.of("deviceIds", List.of(), "canControl", false)).status);
        JsonNode shared = post("/api/admin/mcp/list", admin, Map.of()).body.get("shared");
        assertEquals(1, shared.get("deviceIds").size());
        String link = "/mcp/" + shared.get("token").asText();

        assertEquals(LOOK_TOOLS.size() + 1, names(mcp(link, "tools/list", Map.of())).size());
        JsonNode phones = JSON.readTree(tool(link, "list_phones", Map.of()).get("content").get(0).get("text").asText());
        assertEquals(DEVICE, phones.get(0).get("phone_id").asText());
        assertTrue(phones.get(0).get("online").asBoolean());
        assertFalse(tool(link, "get_status", Map.of("phone_id", DEVICE)).get("isError").asBoolean());
        assertTrue(tool(link, "get_status", Map.of()).get("isError").asBoolean());

        assertEquals(200, post("/api/admin/mcp/update-shared", admin, Map.of("deviceIds", List.of(), "enabled", true, "canControl", true)).status);
        assertTrue(tool(link, "get_status", Map.of("phone_id", DEVICE)).get("isError").asBoolean(), "not chosen any more");
        assertEquals(23, names(mcp(link, "tools/list", Map.of())).size());
        assertEquals(200, post("/api/admin/mcp/update-shared", admin, Map.of("deviceIds", List.of(DEVICE), "enabled", false, "canControl", true)).status);
        assertEquals(404, mcp(link, "ping", Map.of()).status);
        assertEquals(200, post("/api/admin/mcp/delete-shared", admin, Map.of()).status);
        assertTrue(post("/api/admin/mcp/list", admin, Map.of()).body.get("shared").isNull());
    }

    private String text(String link, String name, Map<String, ?> arguments) throws Exception {
        return tool(link, name, arguments).get("content").get(0).get("text").asText();
    }

    private HttpResponse<String> open(String link, String accept) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.httpPort() + link))
                .header("Accept", accept).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void anAgentGetsSkillsWithItsLink() throws Exception {
        phoneToken();
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", false));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();
        JsonNode skills = mcp(link, "skills/list", Map.of()).body.get("result").get("skills");
        assertEquals(3, skills.size(), "only those that need no control");
        for (JsonNode skill : skills) {
            String uri = skill.get("uri").asText();
            String file = mcp(link, "resources/read", Map.of("uri", uri)).body.get("result").get("contents").get(0).get("text").asText();
            byte[] bytes = file.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(bytes.length, skill.get("resources").get(0).get("size").asInt());
            assertEquals("sha256:" + java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)),
                    skill.get("resources").get(0).get("digest").asText());
            assertEquals(skill, mcp(link, "skills/get", Map.of("uri", uri)).body.get("result").get("skill"));
            String name = skill.get("frontmatter").get("name").asText();
            assertEquals(file, text(link, "get_guide", Map.of("name", name)));
            assertTrue(mcp(link, "prompts/get", Map.of("name", name)).body.get("result").get("messages").get(0)
                    .get("content").get("text").asText().startsWith("# "));
        }
        assertEquals(-32602, mcp(link, "skills/get", Map.of("uri", "skill://find-phone/SKILL.md")).body.get("error").get("code").asInt());
        assertTrue(tool(link, "get_guide", Map.of("name", "find-phone")).get("isError").asBoolean());

        HttpResponse<String> page = open(link, "text/html");
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains(link) && page.body().contains("check-phone") && !page.body().contains("find-phone"));
        assertEquals(405, open(link, "text/event-stream").statusCode());
        assertEquals(404, open("/mcp/wrong", "text/html").statusCode());
    }

    @Test
    void anAgentReadsHistoryAndChangesEvents() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setEventRules(ussoi.v1.EventRules.newBuilder()
                .addRules(EventRule.newBuilder().setRuleId("low").setTrigger(EventTrigger.EVENT_TRIGGER_BATTERY_LOW).setThreshold(20)
                        .setEnabled(true).setBuiltIn(true)))));
        phone.send(Envelope.newBuilder().setTelemetry(Telemetry.newBuilder().setBatteryPercent(55)
                .setLocation(ussoi.v1.Location.newBuilder().setLatitude(1).setLongitude(2).setFixAtMs(5))));
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();
        JsonNode history = JSON.readTree(text(link, "get_history", Map.of("points", 5)));
        for (int i = 0; i < 50 && history.get("readings").isEmpty(); i++) {
            Thread.sleep(50);
            history = JSON.readTree(text(link, "get_history", Map.of("points", 5)));
        }
        assertEquals(55, history.get("readings").get(0).get("battery_percent").asInt());
        assertEquals(2, JSON.readTree(text(link, "get_route", Map.of())).get("places").get(0).get("longitude").asInt());
        assertTrue(tool(link, "get_route", Map.of("from", "2020-01-01T00:00:00Z")).get("isError").asBoolean());
        assertTrue(tool(link, "get_history", Map.of("from", "yesterday")).get("isError").asBoolean());
        assertEquals("[]", text(link, "wait_for_alert", Map.of("seconds", 1)));
        assertTrue(tool(link, "remove_event", Map.of("event_id", "low")).get("isError").asBoolean(), "it came with the app");
        assertTrue(tool(link, "save_event", Map.of("event_id", "low", "happens_when", "moved")).get("isError").asBoolean());

        var saved = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return text(link, "save_event", Map.of("event_id", "low", "limit", 30));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals(30, asked.getRequest().getSaveEventRule().getRule().getThreshold());
        assertTrue(asked.getRequest().getSaveEventRule().getRule().getEnabled());
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        assertTrue(saved.get(5, TimeUnit.SECONDS).contains("low"));
        assertEquals("agent", JSON.readTree(text(link, "get_commands", Map.of())).get(0).get("by").asText());

        var details = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return text(link, "get_device", Map.of());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        asked = phone.await(Envelope.BodyCase.REQUEST);
        assertTrue(asked.getRequest().hasGetDeviceInfo());
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(Response.newBuilder()
                .setDeviceInfo(ussoi.v1.DeviceInfo.newBuilder().setRamTotalBytes(8_000_000_000L))));
        assertEquals(8000, JSON.readTree(details.get(5, TimeUnit.SECONDS)).get("memory_total_mb").asInt());
    }

    @Test
    void anAgentRecordsWithChosenSettings() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        var size = ussoi.v1.VideoSize.newBuilder().setWidth(1280).setHeight(720).addFps(30).addFps(60);
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder()
                .setCameraList(ussoi.v1.CameraList.newBuilder().addCameras(ussoi.v1.Camera.newBuilder().setCameraId("0").setLabel("Back").addSizes(size)))));
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();

        assertEquals(60, JSON.readTree(text(link, "get_cameras", Map.of())).get("cameras").get(0).get("sizes").get(0).get("fps").get(1).asInt());
        assertTrue(tool(link, "start_recording", Map.of("width", 1, "height", 1)).get("isError").asBoolean());
        assertTrue(tool(link, "start_recording", Map.of("fps", 50)).get("isError").asBoolean());
        var started = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return text(link, "start_recording", Map.of("camera_ids", List.of("0"), "fps", 60, "bitrate_kbps", 4000, "sound", false));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals(60, asked.getRequest().getStartRecording().getVideo().getFps());
        assertEquals(4_000_000, asked.getRequest().getStartRecording().getVideo().getBitrateBps());
        assertFalse(asked.getRequest().getStartRecording().getAudio());
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        assertTrue(started.get(5, TimeUnit.SECONDS).contains("1280x720 at 60 fps"));
    }

    private static StreamState.Builder stream(StreamState.Phase phase, String owner) {
        return StreamState.newBuilder().setPhase(phase).setOwnerPeerId(owner).setVideo(ussoi.v1.VideoConfig.newBuilder().setCameraId("1").setWidth(1280).setHeight(720).setFps(30));
    }

    @Test
    void anAgentShowsVideoInThePageOfItsAdminOnly() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder()
                .addCameras(ussoi.v1.Camera.newBuilder().setCameraId("0").setLabel("Back"))
                .addCameras(ussoi.v1.Camera.newBuilder().setCameraId("1").setLabel("Front"))));
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();
        TestSocket other = browser(addUser("op", "operator"));
        String otherId = other.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getPeerId();
        for (int i = 0; i < 50 && JSON.readTree(text(link, "get_status", Map.of())).get("cameras").size() < 2; i++) Thread.sleep(50);

        JsonNode nobody = tool(link, "start_video", Map.of());
        assertTrue(nobody.get("isError").asBoolean() && textOf(nobody).contains("no page"), "the page of somebody else does not count");
        TestSocket page = browser(admin);
        String pageId = page.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getPeerId();
        assertTrue(tool(link, "start_video", Map.of("camera_ids", List.of("0", "1"))).get("isError").asBoolean(), "it shows one camera at a time");
        assertTrue(tool(link, "change_video", Map.of("paused", true)).get("isError").asBoolean(), "nothing runs");

        var started = later(link, "start_video", Map.of("camera_ids", List.of("1"), "sound", true));
        var wish = page.await(Envelope.BodyCase.SHOW_VIDEO).getShowVideo();
        assertTrue(wish.getOn() && wish.getAudio());
        assertEquals(List.of("1"), wish.getView().getCameraIdsList());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(stream(StreamState.Phase.PHASE_LIVE, pageId))));
        assertTrue(textOf(started.get(5, TimeUnit.SECONDS)).contains("Front in 1280x720"));

        var changed = later(link, "change_video", Map.of("camera_ids", List.of("0"), "rotation", 90));
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals(pageId, asked.getPeerId(), "the phone obeys the owner only");
        assertEquals("0", asked.getRequest().getUpdateStream().getCameraId());
        assertEquals(90, asked.getRequest().getUpdateStream().getRotationDegrees());
        ok(phone, asked);
        assertFalse(changed.get(5, TimeUnit.SECONDS).get("isError").asBoolean());

        var stopped = later(link, "stop_video", Map.of());
        assertFalse(page.await(Envelope.BodyCase.SHOW_VIDEO).getShowVideo().getOn());
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(stream(StreamState.Phase.PHASE_OFF, ""))));
        assertFalse(stopped.get(8, TimeUnit.SECONDS).get("isError").asBoolean());

        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(stream(StreamState.Phase.PHASE_LIVE, otherId))));
        for (int i = 0; i < 50 && !JSON.readTree(text(link, "get_status", Map.of())).get("live_video").get("is_watched").asBoolean(); i++) Thread.sleep(50);
        for (String name : List.of("start_video", "stop_video")) assertTrue(textOf(tool(link, name, Map.of())).contains("Somebody else"), name);
        assertTrue(textOf(tool(link, "change_video", Map.of("paused", true))).contains("Somebody else"));
    }

    @Test
    void anAgentOpensSerialDevicesAndDrawsFences() throws Exception {
        TestSocket phone = phone(phoneToken());
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setEventSupport(ussoi.v1.EventSupport.newBuilder()
                .setAreaCorners(true).addTriggers(EventTrigger.EVENT_TRIGGER_AREA_LEFT))));
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(TunnelState.newBuilder().setTunnelId("usb-0").setName("GPS"))));
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();
        for (int i = 0; i < 50 && JSON.readTree(text(link, "get_status", Map.of())).get("serial_devices").isEmpty(); i++) Thread.sleep(50);

        assertTrue(tool(link, "open_serial_device", Map.of("serial_id", "usb-9")).get("isError").asBoolean());
        var opened = later(link, "open_serial_device", Map.of("serial_id", "usb-0", "path", "websocket"));
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals("usb-0", asked.getRequest().getStartTunnel().getTunnelId());
        assertEquals(ussoi.v1.TunnelTransport.TUNNEL_TRANSPORT_WEBSOCKET, asked.getRequest().getStartTunnel().getTransport());
        ok(phone, asked);
        assertFalse(opened.get(5, TimeUnit.SECONDS).get("isError").asBoolean());

        var a = Map.of("latitude", 10, "longitude", 179.999);
        var b = Map.of("latitude", 10, "longitude", -179.999);
        assertTrue(tool(link, "save_event", Map.of("happens_when", "area_left", "corners", List.of(a, b))).get("isError").asBoolean());
        var saved = later(link, "save_event", Map.of("happens_when", "area_left", "corners", List.of(a, b, Map.of("latitude", 10.002, "longitude", 180))));
        asked = phone.await(Envelope.BodyCase.REQUEST);
        var area = asked.getRequest().getSaveEventRule().getRule().getArea();
        assertEquals(3, area.getCornersCount());
        assertEquals(180, Math.abs(area.getLongitude()), 0.0001);
        assertEquals(134, area.getRadiusM(), 15);
        ok(phone, asked);
        assertFalse(saved.get(5, TimeUnit.SECONDS).get("isError").asBoolean());
    }

    /** Uses a tool while the test plays the phone. */
    private java.util.concurrent.CompletableFuture<JsonNode> later(String link, String name, Map<String, ?> arguments) {
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return tool(link, name, arguments);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static void ok(TestSocket phone, Envelope asked) {
        phone.send(Envelope.newBuilder().setRequestId(asked.getRequestId()).setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
    }

    private static String textOf(JsonNode result) {
        JsonNode content = result.get("content");
        return content.get(content.size() - 1).get("text").asText();
    }

    @Test
    void anAgentGetsPicturesFilesAndTheShellOnlyIfAllowed() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setPictures(true)));
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setCameraList(ussoi.v1.CameraList.newBuilder()
                .addCameras(ussoi.v1.Camera.newBuilder().setCameraId("0").setLabel("Back")))));
        String[] bearer = {"Authorization", "Bearer " + token};
        post("/api/admin/mcp/create", admin, Map.of("deviceId", DEVICE, "canControl", true));
        String link = "/mcp/" + post("/api/admin/mcp/list", admin, Map.of()).body.get("links").get(0).get("token").asText();
        for (String name : List.of("take_photo", "list_files", "read_file", "view_picture", "run_command")) {
            assertEquals(-32602, mcp(link, "tools/call", Map.of("name", name)).body.get("error").get("code").asInt(), name);
        }
        assertEquals(200, post("/api/admin/mcp/update", admin, Map.of("deviceId", DEVICE, "enabled", true, "canControl", false,
                "canTakePictures", true, "canReadFiles", true, "canUseShell", true)).status);
        List<String> names = names(mcp(link, "tools/list", Map.of()));
        assertTrue(names.containsAll(List.of("take_photo", "list_files", "read_file", "view_picture", "run_command")));
        assertFalse(names.contains("start_recording"));

        // A picture.
        var photo = later(link, "take_photo", Map.of());
        Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals("0", asked.getRequest().getOpenPicture().getCameraId());
        TestSocket socket = socket("/ws/device/download?downloadId=" + asked.getRequest().getOpenPicture().getDownloadId(), bearer);
        ok(phone, asked);
        socket.sendBytes(ussoi.v1.DownloadHeader.newBuilder().setFileName("photo.jpg").setSizeBytes(3).build().toByteArray());
        socket.sendBytes(new byte[]{1, 2, 3});
        socket.sendBytes(new byte[0]);
        JsonNode image = photo.get(5, TimeUnit.SECONDS).get("content").get(0);
        assertEquals("image", image.get("type").asText());
        assertArrayEquals(new byte[]{1, 2, 3}, java.util.Base64.getDecoder().decode(image.get("data").asText()));

        // A part of a file.
        var file = later(link, "read_file", Map.of("path", "/a.txt", "from_byte", 2));
        asked = phone.await(Envelope.BodyCase.REQUEST);
        assertEquals("/a.txt", asked.getRequest().getOpenDownload().getPath());
        socket = socket("/ws/device/download?downloadId=" + asked.getRequest().getOpenDownload().getDownloadId(), bearer);
        ok(phone, asked);
        socket.sendBytes(ussoi.v1.DownloadHeader.newBuilder().setFileName("a.txt").setSizeBytes(5).build().toByteArray());
        socket.sendBytes(new byte[]{'h', 'e', 'l', 'l', 'o'});
        socket.sendBytes(new byte[0]);
        assertEquals("llo", JSON.readTree(textOf(file.get(5, TimeUnit.SECONDS))).get("text").asText());

        // Two folders at once: the second waits for the first. This phone has an app that does not encrypt.
        for (int i = 0; i < 2; i++) {
            var folder = later(link, "list_files", Map.of("path", "/f"));
            asked = phone.await(Envelope.BodyCase.REQUEST);
            socket = socket("/ws/device/browse?browseSessionId=" + asked.getRequest().getOpenBrowseSession().getBrowseSessionId(), bearer);
            ok(phone, asked);
            socket.sendBytes(ussoi.v1.BrowseMessage.newBuilder().setAccess(ussoi.v1.BrowseAccess.newBuilder()
                    .setFiles(i == 0 ? ussoi.v1.BrowseAccess.State.STATE_READY : ussoi.v1.BrowseAccess.State.STATE_OFF)).build().toByteArray());
            if (i == 0) {
                var wanted = ussoi.v1.BrowseMessage.parseFrom(socket.nextBytes()).getRequest();
                assertEquals("/f", wanted.getListFolder().getPath());
                socket.sendBytes(ussoi.v1.BrowseMessage.newBuilder().setResponse(ussoi.v1.BrowseResponse.newBuilder().setId(wanted.getId()).setIsLast(true)
                        .setFolder(ussoi.v1.FolderListing.newBuilder().addEntries(ussoi.v1.FolderEntry.newBuilder().setName("x").setPath("/f/x")))).build().toByteArray());
                assertEquals("/f/x", JSON.readTree(textOf(folder.get(5, TimeUnit.SECONDS))).get("entries").get(0).get("path").asText());
            } else {
                assertTrue(textOf(folder.get(5, TimeUnit.SECONDS)).contains("Files are off"));
            }
        }

        // The shell. The echo of what is typed must not be taken for the output.
        var run = later(link, "run_command", Map.of("command", "echo hi; false"));
        asked = phone.await(Envelope.BodyCase.REQUEST);
        socket = socket("/ws/device/shell?shellId=" + asked.getRequest().getOpenShell().getShellId(), bearer);
        ok(phone, asked);
        assertTrue(ussoi.v1.ShellMessage.parseFrom(socket.nextBytes()).hasSize());
        String typed = ussoi.v1.ShellMessage.parseFrom(socket.nextBytes()).getData().toStringUtf8();
        print(socket, typed);
        print(socket, typed.substring(typed.lastIndexOf("echo ") + 5).replace("\"\"", ""));
        typed = ussoi.v1.ShellMessage.parseFrom(socket.nextBytes()).getData().toStringUtf8();
        assertTrue(typed.contains("echo hi; false"));
        String end = typed.substring(typed.lastIndexOf("echo ") + 5).replace("\"\"", "").replace("$?", "1").strip();
        print(socket, "\u001b[32mhi\u001b[0m\r\n" + end.substring(0, 5));
        print(socket, end.substring(5) + "\r\n");
        JsonNode output = JSON.readTree(textOf(run.get(5, TimeUnit.SECONDS)));
        assertEquals("hi", output.get("output").asText());
        assertEquals(1, output.get("exit_code").asInt());
        assertFalse(text(link, "get_commands", Map.of()).contains("echo hi"), "an agent does not see what was typed");
        assertTrue(post("/api/admin/activity/list", admin, Map.of()).body.toString().contains("echo hi; false"));
    }

    private static void print(TestSocket shell, String text) {
        shell.sendBytes(ussoi.v1.ShellMessage.newBuilder().setData(com.google.protobuf.ByteString.copyFromUtf8(text)).build().toByteArray());
    }
}
