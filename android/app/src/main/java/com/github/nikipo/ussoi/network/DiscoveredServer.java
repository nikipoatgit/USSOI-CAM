package com.github.nikipo.ussoi.network;

import com.github.nikipo.ussoi.control.Protocol;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * One answer to the search for servers, from {@link ServerDiscovery}. It is not proof of identity: anyone on the
 * network can send one.
 */
public final class DiscoveredServer {

    /** The name the server announces, by default that of its computer. */
    public final String name;
    /** For people, such as "192.168.1.10:8080". */
    public final String address;
    /** The protocol version the server announces. 0 if it is missing or not a number. */
    final int protocol;
    /** The oldest one it still takes from an app. The same as {@link #protocol} if it does not say. */
    private final int oldestProtocol;

    DiscoveredServer(String name, String address, int protocol, int oldestProtocol) {
        this.name = name;
        this.address = address;
        this.protocol = protocol;
        this.oldestProtocol = oldestProtocol;
    }

    /**
     * Makes a server from an mDNS answer, with its first private IPv4 address.
     *
     * @param txt the TXT record of the answer
     * @return {@code null} if there is no private IPv4 address in the answer
     */
    static DiscoveredServer from(String name, List<InetAddress> hosts, int port, Map<String, byte[]> txt) {
        for (InetAddress host : hosts) {
            if (host instanceof Inet4Address && host.isSiteLocalAddress() && port > 0) {
                return new DiscoveredServer(name, host.getHostAddress() + ":" + port,
                        number(txt, "protocol", 0), number(txt, "oldestProtocol", number(txt, "protocol", 0)));
            }
        }
        return null;
    }

    /** The address for {@link ServerAddress#parse}. Always http, because servers announce their HTTP port. */
    public String url() {
        return "http://" + address;
    }

    /** Whether the server takes the protocol version of this app. */
    public boolean isCompatible() {
        return oldestProtocol <= Protocol.VERSION && Protocol.VERSION <= protocol;
    }

    private static int number(Map<String, byte[]> txt, String key, int missing) {
        byte[] value = txt.get(key);
        try {
            return value == null ? missing : Integer.parseInt(new String(value, StandardCharsets.UTF_8).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
