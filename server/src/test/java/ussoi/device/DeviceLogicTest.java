package ussoi.device;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import ussoi.db.SettingsStore.TurnServerConfig;
import ussoi.device.DeviceLink.Event;
import ussoi.device.DeviceLink.State;
import ussoi.device.PendingRequests.Pending;
import ussoi.v1.GetDeviceInfo;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.StartStream;
import ussoi.v1.StreamMode;
import ussoi.v1.VideoConfig;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class DeviceLogicTest {
    @Test
    void linkFollowsTheSocket() {
        DeviceLink link = new DeviceLink();
        assertFalse(link.on(Event.HELLO));
        assertFalse(link.on(Event.DISCONNECTED));
        assertEquals(State.OFFLINE, link.state());

        assertTrue(link.on(Event.CONNECTED));
        assertEquals(State.GREETING, link.state());
        assertTrue(link.online());
        assertTrue(link.on(Event.HELLO));
        assertEquals(State.READY, link.state());
        assertTrue(link.on(Event.CONNECTED));
        assertEquals(State.GREETING, link.state());
        assertTrue(link.on(Event.DISCONNECTED));
        assertFalse(link.online());
    }

    @Test
    void commandNamesDoNotDependOnTheLanguageOfTheComputer() {
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.of("tr"));
        try {
            Request request = Request.newBuilder().setGetDeviceInfo(GetDeviceInfo.getDefaultInstance()).build();
            assertEquals("get_device_info", DeviceSession.commandName(request));
        } finally {
            Locale.setDefault(before);
        }
    }

    private static Pending pending(String peer, String user, String id, String command) {
        return new Pending(peer, user, id, command, ByteString.EMPTY);
    }

    private static String add(PendingRequests pending, String peer, String user, String id, String command) {
        return pending.add(pending(peer, user, id, command)).orElseThrow().phoneId();
    }

    @Test
    void sameIdFromTwoBrowsersStaysApart() {
        PendingRequests pending = new PendingRequests();
        String a = add(pending, "p-a", "u", "1", "stop_stream");
        String b = add(pending, "p-b", "u", "1", "stop_stream");
        assertNotEquals(a, b);
        assertEquals("1", PendingRequests.originalId(a));
        assertEquals("p-b", pending.take(b).getFirst().peerId());
        assertNull(pending.take(b));
        pending.dropPeer("p-a");
        assertTrue(pending.takeAll().isEmpty());
    }

    @Test
    void waitingCommandsAreLimitedPerUserAndInTotal() {
        PendingRequests pending = new PendingRequests();
        for (int i = 0; i < PendingRequests.MAX; i++) {
            add(pending, "p" + i, "u" + i / PendingRequests.MAX_PER_USER, "r" + i, "c");
            if (i == PendingRequests.MAX_PER_USER - 1) {
                assertTrue(pending.add(pending("p-other", "u0", "x", "c")).isEmpty(), "another connection does not help");
            }
        }
        assertTrue(pending.add(pending("p", "new", "x", "c")).isEmpty());
        assertTrue(pending.add(pending("p", "new", "x", "get_device_info")).isPresent());
        assertEquals(PendingRequests.MAX + 1, pending.takeAll().size());
    }

    @Test
    void viewersAskingForDetailsCannotKeepOperatorsOut() {
        PendingRequests pending = new PendingRequests();
        int forwarded = 0;
        for (int user = 0; user < 20; user++) {
            for (int i = 0; i < 50; i++) {
                var added = pending.add(pending("p" + user, "viewer" + user, "i" + i, "get_device_info"));
                if (added.isPresent() && added.get().forward()) forwarded++;
            }
        }
        assertEquals(1, forwarded, "the phone gets one at a time");
        String stop = add(pending, "p-op", "op", "1", "stop_stream");
        assertEquals(1, pending.take(stop).size());

        // The one who asked first leaves; its answer still serves the others, and only then the phone is asked again.
        pending.dropPeer("p0");
        String info = add(pending, "p-op", "op", "2", "get_device_info");
        assertEquals(19 * PendingRequests.MAX_PER_USER + 1, pending.take(info).size());
        assertTrue(pending.add(pending("p-op", "op", "3", "get_device_info")).orElseThrow().forward());
    }

    @Test
    void everyChoiceGivesItsOwnServersAndNoOther() {
        IceServerProvider ice = new IceServerProvider(List.of("stun:s"), List.of("turn:c1", "turn:c2"), "secret", () -> 0);
        ice.setAdded(List.of(new TurnServerConfig(3, "Home", List.of("turn:h"), "joe", "fixed"), new TurnServerConfig(12, "Office", List.of("turn:o"), "", "other")));
        assertEquals(List.of("stun:s", "turn:c1", "turn:c2", "turn:h", "turn:o"), urls(ice, "auto"));
        assertEquals(List.of("stun:s"), urls(ice, "none"));
        assertEquals(List.of("stun:s", "turn:c1", "turn:c2"), urls(ice, "config"));
        assertEquals(List.of("stun:s", "turn:h"), urls(ice, "3"));
        assertEquals(List.of("stun:s", "turn:o"), urls(ice, "12"));
        assertEquals(List.of("stun:s", "turn:h", "turn:o"), urls(ice, "12,3"));
        assertEquals("Config file + Home", ice.choose("3,config", "p").orElseThrow().name());
        assertTrue(ice.choose("3,99", "p").isEmpty(), "one of them was removed");
        assertEquals("joe", ice.choose("3", "p").orElseThrow().servers().get(1).getUsername());
        for (String unknown : List.of("1", "03", "99999999999999999999999")) {
            assertTrue(IceServerProvider.isChoice(unknown));
            assertTrue(ice.choose(unknown, "p").isEmpty(), unknown);
        }
        for (String wrong : List.of("", "Auto", "-1", "Home", "3 ", "3\n", "3,", ",3", "3,auto", "none,3", "3" + ",3".repeat(20))) assertFalse(IceServerProvider.isChoice(wrong), wrong);

        assertEquals(List.of("config=Config file", "3=Home", "12=Office"),
                ice.choices().stream().map(c -> c.getId() + "=" + c.getName()).toList());
        ice.setAdded(List.of(new TurnServerConfig(4, "Stun", List.of("stun:x", "stun:y"), "", ""), new TurnServerConfig(5, "Both", List.of("stun:z", "turn:z"), "joe", "fixed")));
        assertEquals(List.of("stun:s", "stun:x", "stun:y"), urls(ice, "none"));
        assertEquals(List.of("stun:s", "stun:x", "stun:y", "stun:z", "turn:z"), urls(ice, "5"));
        assertEquals("", ice.choose("none", "p").orElseThrow().servers().get(1).getCredential());
        assertTrue(ice.choose("4", "p").isEmpty());
        assertEquals(2, ice.choices().size(), "STUN is no choice");
        assertFalse(ice.choose("auto", "p").toString().contains("fixed"));

        IceServerProvider empty = new IceServerProvider(List.of(), List.of(), "", () -> 0);
        assertTrue(empty.choose("config", "p").isEmpty());
        assertTrue(urls(empty, "auto").isEmpty());
    }

    private static List<String> urls(IceServerProvider ice, String choice) {
        return ice.choose(choice, "p").orElseThrow().servers().stream().flatMap(s -> s.getUrlsList().stream()).toList();
    }

    @Test
    void theLogNamesTheTurnServer() {
        assertEquals("WebRTC, camera 0, 0x0, 0 fps", describe("auto", ""));
        assertEquals("WebRTC, camera 0, 0x0, 0 fps, no TURN", describe("none", ""));
        assertEquals("WebRTC, camera 0, 0x0, 0 fps, TURN Home", describe("3", "Home"));
    }

    private static String describe(String choice, String name) {
        return CommandFormatter.describe(Request.newBuilder().setStartStream(StartStream.newBuilder().setTurnSelection(choice)
                .setMode(StreamMode.STREAM_MODE_WEBRTC).setVideo(VideoConfig.newBuilder().setCameraId("0"))).build(), name);
    }

    @Test
    void turnCredentialMatchesCoturn() {
        List<IceServer> servers = new IceServerProvider(List.of("stun:s"), List.of("turn:t"), "secret", () -> 0)
                .choose("auto", "p-1").orElseThrow().servers();
        assertEquals(2, servers.size());
        assertEquals("43200:p-1", servers.get(1).getUsername());
        // printf '%s' 43200:p-1 | openssl dgst -sha1 -hmac secret -binary | base64
        assertEquals("MoYWbTdwPgcLhCjXg4D4EH7l3Xg=", servers.get(1).getCredential());
    }
}
