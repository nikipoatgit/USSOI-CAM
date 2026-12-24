package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.control.Protocol;

import org.junit.Test;

public class ServerAddressTest {

    @Test
    public void assumesHttps() {
        ServerAddress address = ServerAddress.parse(" station.example.com ");
        assertEquals("https://station.example.com/api/auth/device", address.loginUrl().toString());
    }

    @Test
    public void keepsPortSchemeAndPath() {
        ServerAddress address = ServerAddress.parse("http://192.168.1.10:8080/gs/?x=1#y");
        assertEquals("http://192.168.1.10:8080/gs/ws/device/control?protocol=" + Protocol.VERSION, address.controlUrl().toString());
        assertEquals("http://192.168.1.10:8080/gs/ws/device/tunnel?tunnelId=bt-00AA", address.tunnelUrl("bt-00AA").toString());
    }

    @Test
    public void warnsOnlyAboutPlainHttpThatLeavesTheLan() {
        for (String local : new String[]{"192.168.1.10:8080", "10.0.0.2", "172.16.0.1", "172.31.9.9", "127.0.0.1",
                "localhost", "station.local", "[fd12::1]", "[fe80::1]"}) {
            assertFalse(local, ServerAddress.parse("http://" + local).isExposed());
        }
        for (String remote : new String[]{"203.0.113.5", "172.32.0.1", "192.169.1.1", "station.example.com",
                "10.example.com", "[2001:db8::1]"}) {
            assertTrue(remote, ServerAddress.parse("http://" + remote).isExposed());
        }
        assertFalse(ServerAddress.parse("station.example.com").isExposed());
    }

    @Test
    public void knowsTheSameServer() {
        assertTrue(ServerAddress.same("http://192.168.1.10:8080", " http://192.168.1.10:8080/ "));
        assertFalse(ServerAddress.same("http://192.168.1.10:8080", "192.168.1.10:8080"));
        assertFalse(ServerAddress.same("", ""));
    }

    @Test
    public void refusesWhatIsNoAddress() {
        assertNull(ServerAddress.parse(""));
        assertNull(ServerAddress.parse(null));
        assertNull(ServerAddress.parse("ftp://host"));
        assertNull(ServerAddress.parse("http://"));
        assertNull(ServerAddress.parse("host:99999"));
    }
}
