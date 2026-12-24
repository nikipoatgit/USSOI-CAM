package ussoi.lan;

import java.io.IOException;
import java.net.Inet4Address;

/** The server's entry in the mDNS of one network. Both methods may block for seconds. */
interface Announcement {
    /** Makes an announcement. {@link LanAnnouncer} gets it from outside, so that tests send nothing. */
    interface Starter {
        /** Announces the server on one address of this computer. May block for seconds too. */
        Announcement start(Inet4Address address) throws IOException;
    }

    /** False if it has stopped working and must be replaced. Asked once per look at the network. */
    boolean works();

    /** Says goodbye, so that phones drop the server from their list at once. */
    void close() throws IOException;
}
