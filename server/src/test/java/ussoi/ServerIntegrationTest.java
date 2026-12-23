package ussoi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.ByteString;
import com.google.protobuf.UnknownFieldSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.auth.TestSealer;
import ussoi.v1.*;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.Socket;
import java.net.SocketException;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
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
    private Server server;
    private String adminPassword;
    private String admin;

    @BeforeEach
    void start() throws Exception {
        startServer();
        admin = login("admin", adminPassword);
        assertEquals(200, postSealed("/api/user/rooms/add", admin, Map.of("roomId", "r1", "roomName", "Field", "password", "room-password")).status);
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
        PrintStream console = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            server = new Server(Config.parse(p, Map.of()));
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
        return post("/api/key", null, Map.of()).body;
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
        Http r = postSealed("/api/user/login", null, Map.of("userId", user, "password", password));
        assertEquals(200, r.status);
        assertTrue(r.cookie.contains("HTTPOnly") && r.cookie.contains("SameSite=Strict"));
        assertFalse(r.cookie.contains("Secure"));
        return r.cookie.split(";")[0];
    }

    private String addUser(String id, String role) throws Exception {
        assertEquals(200, postSealed("/api/admin/users/add", admin,
                Map.of("userId", id, "name", id, "password", "password-" + id, "role", role, "allRooms", true)).status);
        return login(id, "password-" + id);
    }

    private Http phoneLogin(String roomPassword, int version) throws Exception {
        return phoneLogin(key(), roomPassword, version);
    }

    private Http phoneLogin(JsonNode key, String roomPassword, int version) throws Exception {
        Map<String, Object> body = new HashMap<>(seal(key, "/api/device/authenticate", Map.of("roomId", "r1",
                "roomPwd", roomPassword, "deviceId", DEVICE, "deviceName", "Drone", "appVersion", "3.0.0")));
        body.put("protocolVersion", version);
        return post("/api/device/authenticate", null, body);
    }

    private String phoneToken() throws Exception {
        return phoneLogin("room-password", 3).body.get("deviceToken").asText();
    }

    private TestSocket socket(String path, String... headers) {
        return TestSocket.open(client, "ws://127.0.0.1:" + server.httpPort() + path, headers);
    }

    private TestSocket phone(String token) throws Exception {
        TestSocket phone = socket("/ws/device/control", "Authorization", "Bearer " + token);
        assertTrue(phone.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getIceServersCount() > 0);
        phone.send(Envelope.newBuilder().setDeviceHello(DeviceHello.newBuilder().setAppVersion("3.0.0")));
        return phone;
    }

    private TestSocket browser(String cookie) {
        return socket("/ws/user?x=1&deviceId=" + DEVICE, "Cookie", cookie);
    }

    private static Envelope.Builder request(String id, Request.Builder request) {
        return Envelope.newBuilder().setRequestId(id).setRequest(request);
    }

    private static Request.Builder info() {
        return Request.newBuilder().setGetInfo(GetInfo.getDefaultInstance());
    }

    private static Request.Builder takeOver() {
        return Request.newBuilder().setStartStream(StartStream.newBuilder().setTakeOver(true));
    }

    @Test
    void phoneLoginRules() throws Exception {
        assertEquals(426, phoneLogin("room-password", 2).status);
        assertEquals(401, phoneLogin("wrong-password", 3).status);
        JsonNode key = key();
        assertEquals(200, phoneLogin(key, "room-password", 3).status);
        assertEquals(503, phoneLogin(key, "room-password", 3).status, "a challenge works once, and the phone retries");
        assertEquals(4401, socket("/ws/device/control", "Authorization", "Bearer nonsense").closeCode());
        assertEquals(4401, socket("/ws/device/control").closeCode());
    }

    @Test
    void passwordsAreAcceptedOnlyEncryptedOnceAndForTheirPath() throws Exception {
        String login = "/api/user/login";
        Map<String, String> fields = Map.of("userId", "admin", "password", adminPassword);
        assertEquals(400, post(login, null, fields).status, "not encrypted");
        assertEquals(400, post("/api/user/rooms/add", admin, Map.of("roomId", "r2", "roomName", "R", "password", "room-password")).status);

        Map<String, Object> sealed = seal(key(), login, fields);
        assertEquals(503, post("/api/admin/users/password", admin, sealed).status, "made for another path");
        assertEquals(200, post(login, null, sealed).status);
        assertEquals(503, post(login, null, sealed).status, "a recorded login is useless");

        assertEquals(503, post(login, null, Map.of("sealed", "bm90IHNlYWxlZA==")).status);
        assertEquals(503, post(login, null, Map.of("sealed", "?")).status);
        assertEquals(401, postSealed("/api/admin/users/add", null, fields).status, "encryption does not replace the login");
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
        assertEquals("3.0.0", helloA.getDevice().getAppVersion());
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
                .setResponse(Response.newBuilder().setInfo(DeviceInfo.newBuilder().setRamFreeBytes(5))));
        Envelope answerB = b.await(Envelope.BodyCase.RESPONSE);
        assertEquals("1", answerB.getRequestId());
        assertEquals(5, answerB.getResponse().getInfo().getRamFreeBytes());
        phone.send(Envelope.newBuilder().setRequestId(fromA.getRequestId())
                .setResponse(Response.newBuilder().setOk(Ok.getDefaultInstance())));
        assertTrue(a.await(Envelope.BodyCase.RESPONSE).getResponse().hasOk());
        assertTrue(b.silentFor(200));

        // Role refusal: the phone never hears of it.
        b.send(request("2", Request.newBuilder().setStopStream(StopStream.getDefaultInstance())));
        assertEquals(ErrorCode.ERROR_CODE_UNAUTHORIZED, b.await(Envelope.BodyCase.RESPONSE).getResponse().getError().getCode());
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
        assertFalse(b.await(Envelope.BodyCase.DEVICE_ONLINE).getDeviceOnline().getOnline());
        a.send(request("6", info()));
        assertEquals(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, a.await(Envelope.BodyCase.RESPONSE).getResponse().getError().getCode());
    }

    @Test
    void signalsPushesAndPeerGone() throws Exception {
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
        assertEquals(peerA, phone.await(Envelope.BodyCase.PEER_GONE).getPeerId());

        // The phone still names an owner that is not connected, for example after a reconnect.
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().setStream(StreamState.newBuilder()
                .setPhase(StreamState.Phase.PHASE_LIVE).setOwnerPeerId("p-old"))));
        assertEquals("p-old", phone.await(Envelope.BodyCase.PEER_GONE).getPeerId());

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
        assertEquals("3.0.0", offline.getDevice().getAppVersion(), "the last hello is remembered");
        phone(token);
        assertTrue(browser.await(Envelope.BodyCase.DEVICE_ONLINE).getDeviceOnline().getOnline());
        JsonNode rooms = post("/api/user/devices", admin, Map.of()).body;
        assertEquals("r1", rooms.get(0).get("roomId").asText());
        assertTrue(rooms.get(0).get("devices").get(0).get("online").asBoolean());
    }

    @Test
    void rawTunnel() throws Exception {
        String token = phoneToken();
        TestSocket phone = phone(token);
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(
                TunnelState.newBuilder().setTunnelId("usb-0").setName("Pixhawk"))));
        TestSocket serial = socket("/ws/device/data?tunnelId=usb-0", "Authorization", "Bearer " + token);
        JsonNode tunnel = null;
        for (int i = 0; i < 50 && (tunnel == null || !tunnel.path("phoneConnected").asBoolean()); i++) {
            Thread.sleep(20);
            tunnel = post("/api/device/tunnels", admin, Map.of("deviceId", DEVICE)).body.get(0);
        }
        assertEquals("Pixhawk", tunnel.get("name").asText());
        assertTrue(tunnel.get("phoneConnected").asBoolean());

        String base = "/ws/data?token=" + tunnel.get("token").asText();
        TestSocket controller = socket(base + "&mode=control");
        TestSocket listener = socket("/ws/data?mode=listen&token=" + tunnel.get("token").asText());
        for (int i = 0; i < 50; i++) {
            tunnel = post("/api/device/tunnels", admin, Map.of("deviceId", DEVICE)).body.get(0);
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

        assertEquals(4404, socket("/ws/data?token=wrong&mode=control").closeCode());

        // Another user has another address, which ends with that user.
        String operator = addUser("op", "operator");
        String theirs = "/ws/data?mode=listen&token="
                + post("/api/device/tunnels", operator, Map.of("deviceId", DEVICE)).body.get(0).get("token").asText();
        TestSocket theirTool = socket(theirs);
        Thread.sleep(200);
        assertEquals(200, postSealed("/api/admin/users/password", admin, Map.of("userId", "op", "password", "password-2")).status);
        assertEquals(4404, theirTool.closeCode());
        assertEquals(4404, socket(theirs).closeCode());
        controller.sendBytes(new byte[]{6});
        assertArrayEquals(new byte[]{6}, serial.nextBytes());
        assertEquals(4404, socket("/ws/device/data?tunnelId=a.b", "Authorization", "Bearer " + token).closeCode());
    }

    @Test
    void endingALoginClosesItsSockets() throws Exception {
        String operator = addUser("op", "operator");
        phone(phoneToken());
        TestSocket mine = browser(admin);
        TestSocket theirs = browser(operator);
        mine.await(Envelope.BodyCase.SERVER_HELLO);
        theirs.await(Envelope.BodyCase.SERVER_HELLO);

        assertEquals(403, post("/api/admin/users", operator, Map.of()).status);
        JsonNode connections = post("/api/admin/connections", admin, Map.of()).body;
        assertEquals(2, connections.get(0).get("browsers").size());

        assertEquals(200, post("/api/admin/users/remove", admin, Map.of("userId", "op")).status);
        assertEquals(4401, theirs.closeCode());
        assertEquals(401, post("/api/user/me", operator, Map.of()).status);
        assertEquals(409, post("/api/admin/users/remove", admin, Map.of("userId", "admin")).status);

        assertEquals("admin", post("/api/user/me", admin, Map.of()).body.get("role").asText());
        assertEquals(200, post("/api/user/logout", admin, Map.of()).status);
        assertEquals(4401, mine.closeCode());
        assertEquals(4401, browser(admin).closeCode());
    }

    @Test
    void removedDeviceIsToldToLogIn() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket browser = browser(admin);
        browser.await(Envelope.BodyCase.SERVER_HELLO);
        assertEquals(200, post("/api/admin/devices/remove", admin, Map.of("deviceId", DEVICE)).status);
        assertEquals(4401, phone.closeCode());
        assertEquals(4404, browser.closeCode());
        assertEquals(4404, browser(admin).closeCode());
    }

    @Test
    void refusesAnUpgradeWithABrokenQuery() throws Exception {
        try (Socket raw = new Socket("127.0.0.1", server.httpPort())) {
            raw.setSoTimeout(5000);
            raw.getOutputStream().write(("GET /ws/user?deviceId=%zz HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\n"
                    + "Upgrade: websocket\r\nContent-Length: 1\r\n\r\na").getBytes(StandardCharsets.US_ASCII));
            assertEquals("HTTP/1.1 400 Bad Request", new BufferedReader(new InputStreamReader(raw.getInputStream())).readLine());
        }
    }

    @Test
    void refusesOtherSitesAndGuessing() throws Exception {
        assertEquals(403, post("/api/user/me", admin, Map.of(), "Origin", "https://evil.example").status);
        assertThrows(Exception.class, () -> socket("/ws/user?deviceId=" + DEVICE, "Cookie", admin, "Origin", "https://evil.example"));
        int status = 0;
        for (int i = 0; i < 11; i++) {
            status = postSealed("/api/user/login", null, Map.of("userId", "admin", "password", "guess")).status;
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
        assertEquals(Envelope.BodyCase.PEER_GONE, Envelope.parseFrom(phone.nextBytes()).getBodyCase(),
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
        assertEquals("admin", post("/api/user/me", admin, Map.of()).body.get("role").asText());
    }

    @Test
    void telemetryAndCommandsAreLoggedForAdmins() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket page = browser(admin);
        page.send(request("1", Request.newBuilder().setStartStream(StartStream.newBuilder()
                .setMode(StreamMode.STREAM_MODE_WEBRTC).setVideo(VideoConfig.newBuilder().setCameraId("0").setWidth(1280).setHeight(720).setFps(30)))));
        page.send(request("2", Request.newBuilder().setStopStream(StopStream.getDefaultInstance())));
        page.send(request("3", info()));
        for (int i = 0; i < 3; i++) {
            Envelope asked = phone.await(Envelope.BodyCase.REQUEST);
            Response.Builder answer = asked.getRequest().hasStartStream()
                    ? Response.newBuilder().setError(ussoi.v1.Error.newBuilder().setMessage("The camera is in use."))
                    : asked.getRequest().hasGetInfo() ? Response.newBuilder().setInfo(DeviceInfo.getDefaultInstance())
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
        JsonNode commands = post("/api/admin/logs/commands", admin, all).body;
        assertEquals(2, commands.size());
        assertEquals("stop_stream", commands.get(0).get("command").asText());
        assertEquals("ok", commands.get(0).get("result").asText());
        assertEquals("WebRTC, camera 0, 1280x720, 30 fps", commands.get(1).get("detail").asText());
        assertEquals("The camera is in use.", commands.get(1).get("result").asText());
        assertEquals("admin", commands.get(1).get("userId").asText());
        JsonNode readings = post("/api/admin/logs/telemetry", admin, all).body;
        assertEquals(1, readings.size(), "at most one a second");
        assertEquals(80, readings.get(0).get("batteryPercent").asInt());
        assertEquals(2.5, readings.get(0).get("longitude").asDouble());
        assertFalse(readings.get(0).has("wifiDbm"));

        assertEquals(403, post("/api/admin/logs/telemetry", addUser("op", "operator"), all).status);
        assertEquals(400, post("/api/admin/logs/telemetry", admin, Map.of("deviceId", DEVICE, "from", 5, "to", 5)).status);
        assertEquals(400, post("/api/admin/settings/logs", admin, Map.of("logTelemetry", true, "keepDays", 0)).status);
        assertEquals(200, post("/api/admin/settings/logs", admin, Map.of("logTelemetry", false, "keepDays", 30)).status);
        Thread.sleep(1100);
        phone.send(Envelope.newBuilder().setTelemetry(Telemetry.getDefaultInstance()));
        page.await(Envelope.BodyCase.TELEMETRY);
        assertEquals(1, post("/api/admin/logs/telemetry", admin, all).body.size());
    }

    @Test
    void turnServersReachConnectedPhonesAndOperatorsAtOnce() throws Exception {
        TestSocket phone = phone(phoneToken());
        TestSocket page = browser(admin);
        TestSocket viewer = browser(addUser("view", "viewer"));
        page.await(Envelope.BodyCase.SERVER_HELLO);
        assertEquals(0, viewer.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getIceServersCount());

        String add = "/api/admin/settings/turn/add";
        Map<String, String> turn = Map.of("url", "turn.example.com:3478", "username", "joe", "password", "relay-password");
        assertEquals(400, post(add, admin, turn).status, "only encrypted");
        assertEquals(400, postSealed(add, admin, Map.of("url", "turn:a b", "username", "", "password", "x")).status);
        assertEquals(400, postSealed(add, admin, Map.of("url", "turn:host:99999", "username", "", "password", "x")).status);
        assertEquals(200, postSealed(add, admin, turn).status);
        for (TestSocket peer : new TestSocket[]{phone, page}) {
            ServerHello hello = peer.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
            IceServer last = hello.getIceServers(hello.getIceServersCount() - 1);
            assertEquals("turn:turn.example.com:3478", last.getUrls(0));
            assertEquals("joe", last.getUsername());
            assertEquals("relay-password", last.getCredential());
        }
        assertEquals(200, postSealed(add, admin, Map.of("url", "turns:[::1]:5349", "username", "", "password", "secret")).status);
        ServerHello hello = phone.await(Envelope.BodyCase.SERVER_HELLO).getServerHello();
        assertTrue(hello.getIceServers(hello.getIceServersCount() - 1).getUsername().endsWith(":" + DEVICE));

        JsonNode settings = post("/api/admin/settings", admin, Map.of()).body;
        assertFalse(settings.toString().contains("relay-password") || settings.toString().contains("secret"));
        assertEquals(2, settings.get("turnServers").size());
        assertTrue(settings.get("logTelemetry").asBoolean());

        server.close();
        startServer();
        TestSocket again = socket("/ws/device/control", "Authorization", "Bearer " + phoneToken());
        assertEquals(hello.getIceServersCount(), again.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getIceServersCount());
        long id = settings.get("turnServers").get(0).get("id").asLong();
        assertEquals(200, post("/api/admin/settings/turn/remove", admin, Map.of("id", id)).status);
        assertEquals(hello.getIceServersCount() - 1, again.await(Envelope.BodyCase.SERVER_HELLO).getServerHello().getIceServersCount());
        assertEquals(404, post("/api/admin/settings/turn/remove", admin, Map.of("id", id)).status);
    }

    @Test
    void usersReachOnlyTheirRooms() throws Exception {
        String add = "/api/user/rooms/add";
        assertEquals(409, postSealed(add, admin, Map.of("roomId", "r1", "roomName", "New", "password", "room-password")).status);
        assertEquals(409, postSealed(add, admin, Map.of("roomId", "r2", "roomName", "FIELD", "password", "room-password")).status);
        assertEquals(200, postSealed(add, admin, Map.of("roomId", "r2", "roomName", "Second", "password", "room-password")).status);
        JsonNode rooms = post("/api/user/devices", admin, Map.of()).body;
        String field = rooms.get(0).get("roomKey").asText();
        String second = rooms.get(1).get("roomKey").asText();
        TestSocket phone = phone(phoneToken());

        String users = "/api/admin/users/add";
        Map<String, Object> joe = new HashMap<>(Map.of("userId", "joe", "name", "Joe", "password", "password-joe", "role", "operator"));
        assertEquals(400, postSealed(users, admin, joe).status, "the rooms must be said");
        joe.putAll(Map.of("allRooms", false, "roomKeys", List.of(second, "unknown")));
        assertEquals(200, postSealed(users, admin, joe).status);
        String cookie = login("joe", "password-joe");
        JsonNode seen = post("/api/user/devices", cookie, Map.of()).body;
        assertEquals(1, seen.size());
        assertEquals("Second", seen.get(0).get("roomName").asText());
        assertEquals(4404, browser(cookie).closeCode());
        assertEquals(404, post("/api/device/tunnels", cookie, Map.of("deviceId", DEVICE)).status);
        assertEquals(404, post("/api/user/rooms/remove", cookie, Map.of("roomKey", field)).status);
        String change = "/api/admin/users/rooms";
        assertEquals(403, post(change, cookie, Map.of("userId", "joe", "allRooms", true)).status);

        // Given at once, and taken away at once, with the open page and the serial address.
        assertEquals(200, post(change, admin, Map.of("userId", "joe", "allRooms", false, "roomKeys", List.of(field))).status);
        TestSocket page = browser(cookie);
        page.await(Envelope.BodyCase.SERVER_HELLO);
        phone.send(Envelope.newBuilder().setDeviceState(DeviceState.newBuilder().addTunnels(TunnelState.newBuilder().setTunnelId("usb-0").setName("USB"))));
        page.await(Envelope.BodyCase.DEVICE_STATE);
        JsonNode tunnels = post("/api/device/tunnels", cookie, Map.of("deviceId", DEVICE)).body;
        for (int i = 0; i < 20 && tunnels.isEmpty(); i++) {
            Thread.sleep(50);
            tunnels = post("/api/device/tunnels", cookie, Map.of("deviceId", DEVICE)).body;
        }
        String serial = "/ws/data?mode=listen&token=" + tunnels.get(0).get("token").asText();
        TestSocket tool = socket(serial);
        Thread.sleep(200);
        assertEquals(200, post(change, admin, Map.of("userId", "joe", "allRooms", false, "roomKeys", List.of())).status);
        assertEquals(1012, page.closeCode());
        assertEquals(4404, tool.closeCode());
        assertEquals(4404, browser(cookie).closeCode());
        assertEquals(4404, socket(serial).closeCode());
        assertEquals(0, post("/api/user/devices", cookie, Map.of()).body.size());

        // Someone who adds a room may enter it.
        assertEquals(200, postSealed(add, cookie, Map.of("roomId", "r3", "roomName", "Own", "password", "room-password")).status);
        JsonNode own = post("/api/user/devices", cookie, Map.of()).body;
        assertEquals("r3", own.get(0).get("roomId").asText());
        assertEquals(200, post("/api/user/rooms/remove", cookie, Map.of("roomKey", own.get(0).get("roomKey").asText())).status);
        JsonNode list = post("/api/admin/users", admin, Map.of()).body;
        assertTrue(list.get(0).get("allRooms").asBoolean());
        assertFalse(list.get(1).get("allRooms").asBoolean());
    }
}
