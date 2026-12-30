package ussoi.device;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import ussoi.db.SettingsStore.TurnServerConfig;
import ussoi.device.DeviceLink.Event;
import ussoi.device.DeviceLink.State;
import ussoi.device.PendingRequests.Pending;
import ussoi.v1.CameraRecording;
import ussoi.v1.CameraView;
import ussoi.v1.GetDeviceInfo;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.StartRecording;
import ussoi.v1.StartStream;
import ussoi.v1.StopRecording;
import ussoi.v1.StreamMode;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.ViewLayout;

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
        assertEquals(List.of("stun:s", "turn:c1?transport=udp", "turn:c1?transport=tcp", "turn:c2?transport=udp", "turn:c2?transport=tcp", "turn:h?transport=udp", "turn:h?transport=tcp", "turn:o?transport=udp", "turn:o?transport=tcp"), urls(ice, "auto"));
        assertEquals(List.of("stun:s"), urls(ice, "none"));
        assertEquals(List.of("stun:s", "turn:c1?transport=udp", "turn:c1?transport=tcp", "turn:c2?transport=udp", "turn:c2?transport=tcp"), urls(ice, "config"));
        assertEquals(List.of("stun:s", "turn:h?transport=udp", "turn:h?transport=tcp"), urls(ice, "3"));
        assertEquals(List.of("stun:s", "turn:o?transport=udp", "turn:o?transport=tcp"), urls(ice, "12"));
        assertEquals(List.of("stun:s", "turn:h?transport=udp", "turn:h?transport=tcp", "turn:o?transport=udp", "turn:o?transport=tcp"), urls(ice, "12,3"));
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
        assertEquals(List.of("stun:s", "stun:x", "stun:y", "stun:z", "turn:z?transport=udp", "turn:z?transport=tcp"), urls(ice, "5"));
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
    void anAddressThatNamesItsTransportStaysAsItIs() {
        IceServerProvider ice = new IceServerProvider(List.of(), List.of("turn:a", "turn:a?transport=udp", "turns:a", "turn:b?transport=tcp"), "s", () -> 0);
        assertEquals(List.of("turn:a?transport=udp", "turn:a?transport=tcp", "turns:a", "turn:b?transport=tcp"), urls(ice, "auto"));
    }

    @Test
    void theServersOwnEndGetsPlainUdpServersWithTheirLogin() {
        IceServerProvider ice = new IceServerProvider(List.of("stun:s", "stuns:t"), List.of(), "", () -> 0);
        ice.setAdded(List.of(new TurnServerConfig(3, "Home", List.of("turn:h:3478?transport=udp", "turn:h?transport=tcp", "turns:h"), "a:b", "p@ s/+")));
        assertEquals(List.of("stun:s", "turn:a%3Ab:p%40%20s%2F%2B@h:3478?transport=udp"),
                IceServerProvider.forServer(ice.choose("auto", "p").orElseThrow()));
        assertEquals(List.of("stun:s"), IceServerProvider.forServer(ice.choose("none", "p").orElseThrow()));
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

    private static String describe(Request.Builder request) {
        return CommandFormatter.describe(request.build(), "");
    }

    private static VideoConfig video(String camera, int width, int height) {
        return VideoConfig.newBuilder().setCameraId(camera).setWidth(width).setHeight(height).setFps(30).build();
    }

    private static CameraView view(ViewLayout layout, String... cameras) {
        return CameraView.newBuilder().addAllCameraIds(List.of(cameras)).setLayout(layout).build();
    }

    private static String describeStart(CameraView view) {
        return describe(Request.newBuilder().setStartStream(StartStream.newBuilder().setTurnSelection("auto")
                .setMode(StreamMode.STREAM_MODE_WEBRTC).setVideo(video("0", 1280, 720)).setView(view)));
    }

    private static String describeUpdate(UpdateStream.Builder update) {
        return describe(Request.newBuilder().setUpdateStream(update));
    }

    @Test
    void theLogNamesTheCamerasOfAView() {
        assertEquals("WebRTC, cameras 0 + usb-1, equal, 1280x720, 30 fps", describeStart(view(ViewLayout.VIEW_LAYOUT_UNSPECIFIED, "0", "usb-1")));
        assertEquals("WebRTC, cameras 0 + 1 + usb-1, side by side, 1280x720, 30 fps", describeStart(view(ViewLayout.VIEW_LAYOUT_SIDE_BY_SIDE, "0", "1", "usb-1")));
        assertEquals("WebRTC, camera 0, 1280x720, 30 fps", describeStart(view(ViewLayout.VIEW_LAYOUT_ONE_LARGE, "0")), "one camera has no layout");
        assertEquals("WebRTC, no camera, 1280x720, 30 fps", describeStart(view(ViewLayout.VIEW_LAYOUT_EQUAL)));

        assertEquals("cameras usb-1 + 0, one large", describeUpdate(UpdateStream.newBuilder().setView(view(ViewLayout.VIEW_LAYOUT_ONE_LARGE, "usb-1", "0"))));
        assertEquals("camera usb-1", describeUpdate(UpdateStream.newBuilder().setCameraId("0").setView(view(ViewLayout.VIEW_LAYOUT_EQUAL, "usb-1"))));
        assertEquals("cameras 0 + 1, unknown layout", describeUpdate(UpdateStream.newBuilder()
                .setView(CameraView.newBuilder().addCameraIds("0").addCameraIds("1").setLayoutValue(99))));
        assertEquals("pause, camera 1", describeUpdate(UpdateStream.newBuilder().setCameraId("1").setPaused(true)));
    }

    @Test
    void theLogNamesTheRecordedCameras() {
        VideoConfig back = video("0", 1920, 1080), usb = video("usb-1", 1280, 720).toBuilder().setBitrateBps(4_000_000).build();
        String alone = describe(Request.newBuilder().setStartRecording(StartRecording.newBuilder().setVideo(back).setAudio(true)));
        assertEquals("camera 0, 1920x1080, 30 fps, with sound", alone);
        assertEquals(alone, describe(Request.newBuilder().setStartRecording(StartRecording.newBuilder().setVideo(usb)
                .addCameras(CameraRecording.newBuilder().setVideo(back).setAudio(true)))), "the phone ignores the single camera");
        assertEquals("camera 0, 1920x1080, 30 fps, with sound; camera usb-1, 1280x720, 30 fps, 4000 kbit/s",
                describe(Request.newBuilder().setStartRecording(StartRecording.newBuilder()
                        .addCameras(CameraRecording.newBuilder().setVideo(back).setAudio(true))
                        .addCameras(CameraRecording.newBuilder().setVideo(usb)))));

        assertEquals("", describe(Request.newBuilder().setStopRecording(StopRecording.getDefaultInstance())));
        assertEquals("camera usb-1", describe(Request.newBuilder().setStopRecording(StopRecording.newBuilder().addCameraIds("usb-1"))));
        assertEquals("cameras 0 + usb-1", describe(Request.newBuilder().setStopRecording(StopRecording.newBuilder().addCameraIds("0").addCameraIds("usb-1"))));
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
