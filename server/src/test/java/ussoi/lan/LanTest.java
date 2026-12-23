package ussoi.lan;

import org.junit.jupiter.api.Test;
import ussoi.lan.LanAddresses.Link;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Which addresses are announced and when. Nothing here touches the network. */
class LanTest {
    private static final InetAddress ANY = ip("0.0.0.0");
    private static final Inet4Address WIRED = ip("192.168.1.10");
    private static final Inet4Address HOTSPOT = ip("10.42.0.1");

    private static Inet4Address ip(String text) {
        try {
            return (Inet4Address) InetAddress.getByName(text);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static Link link(int index, String name, InetAddress... addresses) {
        return new Link(index, name, name, true, false, false, true, List.of(addresses));
    }

    @Test
    void takesPrivateAddressesOfRealNetworksOnly() throws Exception {
        InetAddress a = ip("172.17.0.1");
        List<Link> links = List.of(
                link(3, "wlan0", InetAddress.getByName("fe80::1"), HOTSPOT),
                link(2, "eth0", WIRED, ip("203.0.113.5"), ip("169.254.3.4")),
                link(4, "docker0", a), link(5, "br-0123456789ab", a), link(6, "vethab12", a), link(7, "wg0", a),
                new Link(8, "eth7", "VirtualBox Host-Only Ethernet Adapter", true, false, false, true, List.of(a)),
                new Link(9, "off", "", false, false, false, true, List.of(a)),
                new Link(1, "lo", "", true, true, false, true, List.of(a)),
                new Link(10, "CloudflareWARP", "", true, false, true, true, List.of(a)),
                new Link(11, "nomulticast", "", true, false, false, false, List.of(a)));
        assertEquals(List.of(WIRED, HOTSPOT), List.copyOf(LanAddresses.select(links, ANY)));
        assertEquals(Set.of(HOTSPOT), LanAddresses.select(links, HOTSPOT));
        assertEquals(Set.of(), LanAddresses.select(links, ip("127.0.0.1")));
        assertEquals(Set.of(ip("192.168.7.1")), LanAddresses.select(List.of(link(1, "br-lan", ip("192.168.7.1"))), ANY));
    }

    private final Set<Inet4Address> network = new LinkedHashSet<>();
    private final Set<Inet4Address> broken = new LinkedHashSet<>();
    private final List<String> calls = new ArrayList<>();
    private boolean failing;
    private final LanAnnouncer announcer = new LanAnnouncer(() -> Set.copyOf(network), address -> {
        if (failing) throw new IOException("port taken");
        note("start", address);
        return new Announcement() {
            @Override
            public boolean works() {
                return !broken.remove(address);
            }

            @Override
            public void close() {
                note("stop", address);
            }
        };
    });

    private synchronized void note(String what, Inet4Address address) {
        calls.add(what + " " + address.getHostAddress());
    }

    private void lookExpecting(String... expected) {
        calls.clear();
        announcer.look();
        assertEquals(List.of(expected), calls);
    }

    @Test
    void followsTheNetwork() {
        lookExpecting();
        network.add(WIRED);
        lookExpecting("start 192.168.1.10");
        lookExpecting();
        network.add(HOTSPOT);
        lookExpecting("start 10.42.0.1");
        network.remove(WIRED);
        lookExpecting("stop 192.168.1.10");
        broken.add(HOTSPOT);
        lookExpecting("stop 10.42.0.1", "start 10.42.0.1");
    }

    @Test
    void triesAgainAfterAFailure() {
        network.add(WIRED);
        failing = true;
        lookExpecting();
        failing = false;
        lookExpecting("start 192.168.1.10");
    }

    @Test
    void stoppingEndsEveryAnnouncement() {
        network.addAll(Set.of(WIRED, HOTSPOT));
        announcer.look();
        calls.clear();
        announcer.stop();
        announcer.awaitStopped(5, TimeUnit.SECONDS);
        assertEquals(Set.of("stop 192.168.1.10", "stop 10.42.0.1"), Set.copyOf(calls));
    }
}
