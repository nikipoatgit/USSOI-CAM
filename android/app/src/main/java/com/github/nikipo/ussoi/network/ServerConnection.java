package com.github.nikipo.ussoi.network;

import okio.ByteString;

/** Carries bytes to the server: one {@link ServerSocket}, or something that uses more than one path. */
public interface ServerConnection {

    /**
     * Queues one binary message and returns at once.
     *
     * @return false if the connection is closed or its queue is full: the message was not taken
     */
    boolean send(ByteString bytes);

    /** How many bytes wait in the app because the network, or the server, has not taken them yet. */
    long queuedBytes();

    /** Ends the connection. The listener hears nothing more. */
    void close();

    /** Ends the connection at once, without telling the server. For a network that is already gone. */
    void abort();

    /**
     * The phone changed its network.
     *
     * @return true if the connection goes on over the new one; false if it must be replaced
     */
    default boolean networkChanged() {
        return false;
    }

    /** The control connection is up again, so there is no reason to wait with another try. */
    default void serverReachable() {
    }
}
