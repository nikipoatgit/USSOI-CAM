package com.github.nikipo.ussoi.network;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A line in the list of servers to choose from, as the setup screen shows it. */
public final class ServerListItem {

    public final String name;
    /** For people, such as "192.168.1.10:8080". */
    public final String address;
    /** What is saved when the user chooses this line. */
    public final String url;
    /** Whether app and server have the same protocol version. True for a saved server that is not found. */
    public final boolean compatible;
    /** False for the saved server while the network does not show it. */
    public final boolean found;
    /** Whether this is the saved server. */
    public final boolean chosen;

    private ServerListItem(String name, String address, String url, boolean compatible, boolean found, boolean chosen) {
        this.name = name;
        this.address = address;
        this.url = url;
        this.compatible = compatible;
        this.found = found;
        this.chosen = chosen;
    }

    /**
     * One line per server, in the order they were found. A server that announces itself on two networks of the phone
     * is one line, with the saved address if that is one of them.
     *
     * @param savedName empty if the saved address was typed; then it gets no line of its own
     * @param savedUrl  the saved address, or empty
     * @return a new list; a saved server that the network does not show comes first
     */
    public static List<ServerListItem> of(Collection<DiscoveredServer> found, String savedName, String savedUrl) {
        Map<String, DiscoveredServer> merged = new LinkedHashMap<>();
        for (DiscoveredServer server : found) {
            String port = server.address.substring(server.address.indexOf(':'));
            merged.merge(server.name + port + "/" + server.protocol, server, (first, other) ->
                    ServerAddress.same(other.url(), savedUrl) ? other : first);
        }
        Map<String, ServerListItem> rows = new LinkedHashMap<>();
        boolean savedIsFound = false;
        for (DiscoveredServer server : merged.values()) {
            boolean chosen = ServerAddress.same(server.url(), savedUrl);
            savedIsFound |= chosen;
            // A renamed server can be seen under both names for a while.
            rows.put(server.address, new ServerListItem(server.name, server.address, server.url(),
                    server.isCompatible(),
                    true, chosen));
        }
        List<ServerListItem> list = new ArrayList<>(rows.values());
        if (!savedIsFound && !savedName.isEmpty()) {
            list.add(0, new ServerListItem(savedName, savedUrl.replace("http://", ""), savedUrl, true, false, true));
        }
        return list;
    }
}
