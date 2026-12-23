package ussoi.lan;

import ussoi.Version;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import javax.jmdns.impl.DNSStatefulObject;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Map;

/** Announces the server on one address, as described in proto/README.md. */
final class MdnsAnnouncement implements Announcement {
    private static final String TYPE = "_ussoi._tcp.local.";

    private final JmDNS dns;
    private boolean announcedBefore = true;

    MdnsAnnouncement(Inet4Address address, String name, int port) throws IOException {
        // Not the computer's own name, which the system's mDNS service may announce. The port keeps two servers on one
        // computer apart: they would otherwise end each other's address when they stop.
        String host = "ussoi-" + address.getHostAddress().replace('.', '-') + "-" + port;
        // With the name given here, JmDNS does not ask the DNS server for it.
        dns = JmDNS.create(InetAddress.getByAddress(host, address.getAddress()), host);
        try {
            dns.registerService(ServiceInfo.create(TYPE, name, port, 0, 0,
                    Map.of("protocol", String.valueOf(Version.PROTOCOL), "version", Version.SERVER)));
        } catch (IOException | RuntimeException e) {
            dns.close();
            throw e;
        }
    }

    /** One look without a finished announcement is normal: JmDNS starts over after a name clash or a network error. */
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
