package com.github.nikipo.ussoi.network;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A line in the list of servers to choose from. */
public final class ServerRow {

    public final String name;
    public final String address;
    public final String url;
    public final boolean compatible;
    /** False for the saved server while the network does not show it. */
    public final boolean found;
    public final boolean chosen;

    private ServerRow(String name, String address, String url, boolean compatible, boolean found, boolean chosen) {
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
     */
    public static List<ServerRow> of(Collection<FoundServer> found, String savedName, String savedUrl) {
        Map<String, FoundServer> merged = new LinkedHashMap<>();
        for (FoundServer server : found) {
            String port = server.address.substring(server.address.indexOf(':'));
            merged.merge(server.name + port + "/" + server.protocol, server, (first, other) ->
                    ServerAddress.same(other.url(), savedUrl) ? other : first);
        }
        Map<String, ServerRow> rows = new LinkedHashMap<>();
        boolean savedIsFound = false;
        for (FoundServer server : merged.values()) {
            boolean chosen = ServerAddress.same(server.url(), savedUrl);
            savedIsFound |= chosen;
            // A renamed server can be seen under both names for a while.
            rows.put(server.address, new ServerRow(server.name, server.address, server.url(), server.isCompatible(),
                    true, chosen));
        }
        List<ServerRow> list = new ArrayList<>(rows.values());
        if (!savedIsFound && !savedName.isEmpty()) {
            list.add(0, new ServerRow(savedName, savedUrl.replace("http://", ""), savedUrl, true, false, true));
        }
        return list;
    }
}
