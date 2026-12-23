package com.github.nikipo.ussoi.network;

import com.github.nikipo.ussoi.control.Protocol;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** One answer to the search for servers. It is not proof of identity: anyone on the network can send one. */
public final class FoundServer {

    public final String name;
    /** For people, such as "192.168.1.10:8080". */
    public final String address;
    final int protocol;

    FoundServer(String name, String address, int protocol) {
        this.name = name;
        this.address = address;
        this.protocol = protocol;
    }

    /** Null if there is no private IPv4 address in the answer. */
    static FoundServer from(String name, List<InetAddress> hosts, int port, Map<String, byte[]> txt) {
        for (InetAddress host : hosts) {
            if (host instanceof Inet4Address && host.isSiteLocalAddress() && port > 0) {
                return new FoundServer(name, host.getHostAddress() + ":" + port, protocolOf(txt));
            }
        }
        return null;
    }

    public String url() {
        return "http://" + address;
    }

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
