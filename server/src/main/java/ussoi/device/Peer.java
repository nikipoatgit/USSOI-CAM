package ussoi.device;

import ussoi.v1.Envelope;

/**
 * The far end of a control socket, a phone or a browser. {@link ussoi.ws.ControlSocket} makes the real ones. Other
 * browser connections implement it only to be closed when their login ends. All methods may be called from any thread.
 */
public interface Peer {
    /** Encodes and sends one message. */
    default void send(Envelope envelope) {
        send(envelope.toByteArray());
    }

    /**
     * Sends one message. A closed peer ignores it.
     *
     * @param envelope an encoded Envelope. Several peers may get the same array, so nobody may change it
     */
    void send(byte[] envelope);

    /**
     * Closes the connection.
     *
     * @param code one of {@link ussoi.ws.CloseCode}
     * @param reason short text for people and logs
     */
    void close(int code, String reason);
}
