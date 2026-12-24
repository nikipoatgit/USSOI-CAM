package com.github.nikipo.ussoi.browse;

import java.io.IOException;

import ussoi.v1.BrowseRequest;
import ussoi.v1.BrowseResponse;

/**
 * Reads what an admin asks for. Called on the thread of the browse session.
 * {@link PhoneSource} reads the real data; tests use a fake.
 */
interface BrowseSource {

    /** Takes the answer to one request, in one or more parts. */
    interface Sink {
        /** False once nobody waits for the rest, which then need not be sent. */
        boolean isWanted();

        /**
         * Sends one part of the answer. Waits while the network is busy.
         *
         * @param part   without its id and its last mark, which are filled in here
         * @param isLast true for the final part; nothing may follow it
         * @throws IOException if the connection is lost
         */
        void send(BrowseResponse.Builder part, boolean isLast) throws IOException, InterruptedException;
    }

    /**
     * Reads what the request names and sends it to the sink.
     * May return without a last part once {@link Sink#isWanted} is false.
     *
     * @throws BrowseException if it cannot be read, with a text for the admin
     */
    void read(BrowseRequest request, Sink sink) throws IOException, InterruptedException;

    /** The session is over: nothing more is wanted from this source. */
    void close();
}
