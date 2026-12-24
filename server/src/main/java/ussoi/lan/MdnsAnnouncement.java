package ussoi.lan;

import ussoi.Version;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import javax.jmdns.impl.DNSStatefulObject;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Map;

/**
 * Announces the server on one address, as described in proto/README.md. This is the only class that knows JmDNS. Each
 * address has its own instance, so that a phone never gets an address of another network.
 */
final class MdnsAnnouncement implements Announcement {
    private static final String TYPE = "_ussoi._tcp.local.";

    private final JmDNS dns;
    /** Whether the look before found a finished announcement. True at first, to give a new one time. */
    private boolean announcedBefore = true;

    /**
     * Starts to announce. Blocks for seconds.
     *
     * @throws IOException if mDNS cannot be used on this address
     */
    MdnsAnnouncement(Inet4Address address, String name, int port) throws IOException {
        // Not the computer's own name, which the system's mDNS service may announce. The port keeps two servers on one
        // computer apart: they would otherwise end each other's address when they stop.
        String host = "ussoi-" + address.getHostAddress().replace('.', '-') + "-" + port;
        // With the name given here, JmDNS does not ask the DNS server for it.
        dns = JmDNS.create(InetAddress.getByAddress(host, address.getAddress()), host);
        try {
            dns.registerService(ServiceInfo.create(TYPE, name, port, 0, 0,
                    Map.of("protocol", String.valueOf(Version.PROTOCOL),
                            "oldestProtocol", String.valueOf(Version.OLDEST_PROTOCOL), "version", Version.SERVER)));
        } catch (IOException | RuntimeException e) {
            dns.close();
            throw e;
        }
    }

    /**
     * False after two looks in a row without a finished announcement. One is normal: JmDNS starts over after a name
     * clash or a network error.
     */
    @Override
    public boolean works() {
        boolean announced = ((DNSStatefulObject) dns).isAnnounced();
        boolean works = announced || announcedBefore;
        announcedBefore = announced;
        return works;
    }

    @Override
    public void close() throws IOException {
        dns.close();
    }
}
