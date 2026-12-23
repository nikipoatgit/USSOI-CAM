package ussoi.device;

import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.Test;
import ussoi.auth.Role;
import ussoi.db.Database;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.device.DeviceLink.Event;
import ussoi.device.DeviceLink.State;
import ussoi.device.PendingRequests.Pending;
import ussoi.v1.Envelope;
import ussoi.v1.GetInfo;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.ServerHello;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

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
            Request request = Request.newBuilder().setGetInfo(GetInfo.getDefaultInstance()).build();
            assertEquals("get_info", DeviceSession.commandName(request));
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void sameIdFromTwoBrowsersStaysApart() {
        PendingRequests pending = new PendingRequests();
        String a = pending.add(new Pending("p-a", "1", "get_info")).orElseThrow();
        String b = pending.add(new Pending("p-b", "1", "get_info")).orElseThrow();
        assertNotEquals(a, b);
        assertEquals("1", PendingRequests.originalId(a));
        assertEquals("p-b", pending.take(b).orElseThrow().peerId());
        assertTrue(pending.take(b).isEmpty());
        pending.dropPeer("p-a");
        assertTrue(pending.takeAll().isEmpty());
    }

    @Test
    void waitingRequestsAreLimited() {
        PendingRequests pending = new PendingRequests();
        for (int i = 0; i < PendingRequests.MAX; i++) assertTrue(pending.add(new Pending("p", "r" + i, "c")).isPresent());
        assertTrue(pending.add(new Pending("p", "x", "c")).isEmpty());
        assertEquals(PendingRequests.MAX, pending.takeAll().size());
    }

    @Test
    void longConnectionsGetNewTurnCredentials() {
        AtomicLong now = new AtomicLong();
        IceServers ice = new IceServers(List.of(), List.of("turn:t"), "secret", now::get);
        Database db = new Database();
        DeviceSession session = new DeviceSession(new DeviceStore.Device("d", "r", "Phone", 0, null, null),
                ImmediateEventExecutor.INSTANCE, new DeviceStore(db), null, ice, new EventLog(db));
        FakePeer phone = new FakePeer();
        FakePeer page = new FakePeer();
        session.phoneConnected(phone);
        session.browserConnected(new Browser("p-1", "u", Role.OPERATOR, page));
        now.set(TimeUnit.HOURS.toMillis(IceServers.RENEW_H));
        session.renewIceServers();
        db.close();
        for (FakePeer peer : List.of(phone, page)) {
            ServerHello hello = peer.sent.getLast().getServerHello();
            assertTrue(hello.getIceServers(0).getUsername().startsWith("64800:"));
        }
        assertEquals("p-1", page.sent.getLast().getServerHello().getPeerId());
        assertTrue(page.sent.getLast().getServerHello().getDeviceOnline());
    }

    private static final class FakePeer implements Peer {
        final List<Envelope> sent = new ArrayList<>();

        @Override
        public void send(Envelope envelope) {
            sent.add(envelope);
        }

        @Override
        public void close(int code, String reason) {}
    }

    @Test
    void turnCredentialMatchesCoturn() {
        List<IceServer> servers = new IceServers(List.of("stun:s"), List.of("turn:t"), "secret", () -> 0).forPeer("p-1");
        assertEquals(2, servers.size());
        assertEquals("43200:p-1", servers.get(1).getUsername());
        // printf '%s' 43200:p-1 | openssl dgst -sha1 -hmac secret -binary | base64
        assertEquals("MoYWbTdwPgcLhCjXg4D4EH7l3Xg=", servers.get(1).getCredential());
    }
}
