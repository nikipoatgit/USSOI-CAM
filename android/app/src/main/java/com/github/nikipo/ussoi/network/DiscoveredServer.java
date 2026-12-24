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

    DiscoveredServer(String name, String address, int protocol) {
        this.name = name;
        this.address = address;
        this.protocol = protocol;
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
                return new DiscoveredServer(name, host.getHostAddress() + ":" + port, protocolOf(txt));
            }
        }
        return null;
    }

    /** The address for {@link ServerAddress#parse}. Always http, because servers announce their HTTP port. */
    public String url() {
        return "http://" + address;
    }

    /** Whether the server speaks the same protocol version as this app. */
    public boolean isCompatible() {
        return protocol == Protocol.VERSION;
    }

    private static int protocolOf(Map<String, byte[]> txt) {
        byte[] value = txt.get("protocol");
        try {
            return value == null ? 0 : Integer.parseInt(new String(value, StandardCharsets.UTF_8).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
