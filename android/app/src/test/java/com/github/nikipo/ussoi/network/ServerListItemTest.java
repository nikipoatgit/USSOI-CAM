package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.github.nikipo.ussoi.control.Protocol;

import org.junit.Test;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class ServerListItemTest {

    private static final DiscoveredServer HOME = found("Home", "192.168.1.10:8080");
    private static final DiscoveredServer LAB = found("Lab", "192.168.1.12:8080");

    @Test
    public void marksTheSavedServer() {
        List<ServerListItem> rows = ServerListItem.of(Arrays.asList(HOME, LAB), "Lab", "http://192.168.1.12:8080");
        assertEquals(2, rows.size());
        assertFalse(rows.get(0).chosen);
        assertTrue(rows.get(1).chosen);
    }

    @Test
    public void keepsTheSavedServerThatIsNotFound() {
        List<ServerListItem> rows = ServerListItem.of(Collections.singletonList(LAB), "Home",
                "http://192.168.1.10:8080");
        assertEquals("Home", rows.get(0).name);
        assertEquals("192.168.1.10:8080", rows.get(0).address);
        assertTrue(rows.get(0).chosen);
        assertFalse(rows.get(0).found);
        assertEquals("Lab", rows.get(1).name);
    }

    @Test
    public void typedAddressGetsNoLineOfItsOwn() {
        assertTrue(ServerListItem.of(Collections.emptyList(), "", "https://station.example.com").isEmpty());
        assertTrue(ServerListItem.of(Collections.singletonList(HOME), "", "http://192.168.1.10:8080/").get(0).chosen);
    }

    @Test
    public void sameServerOnTwoNetworksIsOneLine() {
        List<DiscoveredServer> both = Arrays.asList(HOME, found("Home", "10.42.0.1:8080"));
        assertEquals("192.168.1.10:8080", single(ServerListItem.of(both, "", "")).address);
        ServerListItem saved = single(ServerListItem.of(both, "Home", "http://10.42.0.1:8080"));
        assertEquals("10.42.0.1:8080", saved.address);
        assertTrue(saved.chosen);
    }

    @Test
    public void sameNameWithAnotherPortOrVersionIsAnotherServer() {
        assertEquals(3, ServerListItem.of(Arrays.asList(HOME, found("Home", "10.42.0.1:8081"),
                new DiscoveredServer("Home", "10.42.0.2:8080", 2, 2)), "", "").size());
    }

    @Test
    public void renamedServerIsOneLine() {
        assertEquals("New", single(ServerListItem.of(Arrays.asList(HOME, found("New", HOME.address)), "", "")).name);
    }

    @Test
    public void readsAnAnswer() throws Exception {
        List<InetAddress> hosts = Arrays.asList(InetAddress.getByName("fe80::1"), InetAddress.getByName("203.0.113.5"),
                InetAddress.getByName("192.168.1.10"));
        DiscoveredServer server = DiscoveredServer.from("Home", hosts, 8080, protocol("" + Protocol.VERSION));
        assertEquals("http://192.168.1.10:8080", server.url());
        assertTrue(server.isCompatible());
        assertFalse(DiscoveredServer.from("Home", hosts, 8080, protocol("2")).isCompatible());
        assertFalse(DiscoveredServer.from("Home", hosts, 8080, protocol("x")).isCompatible());
        assertTrue("a newer server that still takes this app",
                new DiscoveredServer("Home", "a", Protocol.VERSION + 2, Protocol.VERSION).isCompatible());
        assertFalse(new DiscoveredServer("Home", "a", Protocol.VERSION + 2, Protocol.VERSION + 1).isCompatible());
        assertFalse(DiscoveredServer.from("Home", hosts, 8080, Collections.emptyMap()).isCompatible());
        assertNull(DiscoveredServer.from("Home", hosts.subList(0, 2), 8080, protocol("3")));
    }

    private static DiscoveredServer found(String name, String address) {
        return new DiscoveredServer(name, address, Protocol.VERSION, Protocol.VERSION);
    }

    private static Map<String, byte[]> protocol(String value) {
        return Collections.singletonMap("protocol", value.getBytes(StandardCharsets.UTF_8));
    }

    private static ServerListItem single(List<ServerListItem> rows) {
        assertEquals(1, rows.size());
        return rows.get(0);
    }
}
