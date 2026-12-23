package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ServerAddressTest {

    @Test
    public void assumesHttps() {
        ServerAddress address = ServerAddress.parse(" station.example.com ");
        assertTrue(address.isEncrypted());
        assertEquals("https://station.example.com/api/device/authenticate", address.login().toString());
    }

    @Test
    public void keepsPortSchemeAndPath() {
        ServerAddress address = ServerAddress.parse("http://192.168.1.10:8080/gs/?x=1#y");
        assertFalse(address.isEncrypted());
        assertEquals("http://192.168.1.10:8080/gs/ws/device/control", address.control().toString());
        assertEquals("http://192.168.1.10:8080/gs/ws/device/data?tunnelId=bt-00AA", address.tunnel("bt-00AA").toString());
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
