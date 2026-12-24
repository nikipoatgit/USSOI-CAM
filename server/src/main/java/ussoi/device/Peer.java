package ussoi.device;

import ussoi.v1.Envelope;

/** The far end of a control socket. */
public interface Peer {
    default void send(Envelope envelope) {
        send(envelope.toByteArray());
    }

    /** An encoded Envelope. Several peers may get the same array, so nobody may change it. */
    void send(byte[] envelope);

    void close(int code, String reason);
}
