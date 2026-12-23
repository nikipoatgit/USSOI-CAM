package ussoi.device;

import org.junit.jupiter.api.Test;
import ussoi.device.DeviceLink.Event;
import ussoi.device.DeviceLink.State;
import ussoi.device.PendingRequests.Pending;
import ussoi.v1.IceServer;

import java.util.List;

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
    void turnCredentialMatchesCoturn() {
        List<IceServer> servers = new IceServers(List.of("stun:s"), List.of("turn:t"), "secret", () -> 0).forPeer("p-1");
        assertEquals(2, servers.size());
        assertEquals("43200:p-1", servers.get(1).getUsername());
        // printf '%s' 43200:p-1 | openssl dgst -sha1 -hmac secret -binary | base64
        assertEquals("MoYWbTdwPgcLhCjXg4D4EH7l3Xg=", servers.get(1).getCredential());
    }
}
