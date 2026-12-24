package ussoi.lan;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds the addresses under which phones and browsers on the local network reach this computer. Only private IPv4
 * addresses count.
 */
public final class LanAddresses {
    /**
     * The parts of a network interface that decide. A plain record, so that tests can make their own.
     *
     * @param index number given by the system; lower ones come first in the result
     * @param label the readable name, which matters on Windows
     */
    record Link(int index, String name, String label, boolean up, boolean loopback, boolean pointToPoint,
                boolean multicast, List<InetAddress> addresses) {
        static Link of(NetworkInterface nic) {
            try {
                String label = nic.getDisplayName() == null ? "" : nic.getDisplayName();
                return new Link(nic.getIndex(), nic.getName(), label, nic.isUp(), nic.isLoopback(), nic.isPointToPoint(),
                        nic.supportsMulticast(), nic.inetAddresses().toList());
            } catch (SocketException e) {
                // It went away while being read.
                return new Link(nic.getIndex(), nic.getName(), "", false, false, false, false, List.of());
            }
        }
    }

    /**
     * Container, virtual machine and VPN interfaces that look like a LAN. No phone is on them. Java cannot tell them
     * from a real network, so their names decide.
     */
    private static final Pattern VIRTUAL_NAME = Pattern.compile(
            "(docker|br-[0-9a-f]{12}|veth|podman|cni|flannel|cali|virbr|lxcbr|lxdbr|vboxnet|vmnet|tun|tap|wg|zt|tailscale).*");
    /** The same for Windows, where only the readable name tells. */
    private static final Pattern VIRTUAL_LABEL = Pattern.compile(
            ".*(virtualbox|vmware|openvpn|tap-windows|zerotier|wireguard).*");

    /**
     * Reads the network interfaces as they are at this moment.
     *
     * @param bind the address the server listens on, may be the wildcard
     * @return in the order of the interfaces, empty if there is no LAN
     */
    public static Set<Inet4Address> find(InetAddress bind) throws SocketException {
        return select(NetworkInterface.networkInterfaces().map(Link::of).toList(), bind);
    }

    static Set<Inet4Address> select(List<Link> links, InetAddress bind) {
        Set<Inet4Address> found = new LinkedHashSet<>();
        links.stream().sorted(Comparator.comparingInt(Link::index)).filter(LanAddresses::isLan)
                .flatMap(link -> link.addresses.stream())
                .filter(address -> address instanceof Inet4Address && address.isSiteLocalAddress())
                .filter(address -> bind.isAnyLocalAddress() || bind.equals(address))
                .forEach(address -> found.add((Inet4Address) address));
        return found;
    }

    private static boolean isLan(Link link) {
        return link.up && link.multicast && !link.loopback && !link.pointToPoint
                && !VIRTUAL_NAME.matcher(link.name.toLowerCase(Locale.ROOT)).matches()
                && !VIRTUAL_LABEL.matcher(link.label.toLowerCase(Locale.ROOT)).matches();
    }

    private LanAddresses() {}
}
