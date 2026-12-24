package com.github.nikipo.ussoi.browse;

import java.io.IOException;

import ussoi.v1.BrowseReply;
import ussoi.v1.BrowseRequest;

/** Reads what an admin asks for. Called on the thread of the browse session. */
interface BrowseSource {

    interface Sink {
        /** False once nobody waits for the rest, which then need not be sent. */
        boolean isWanted();

        /** Waits while the network is busy. */
        void send(BrowseReply.Builder part, boolean last) throws IOException, InterruptedException;
    }

    void read(BrowseRequest request, Sink sink) throws IOException, InterruptedException;

    /** The session is over: nothing more is wanted from this source. */
    void close();
}
