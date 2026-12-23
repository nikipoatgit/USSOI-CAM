package ussoi.device;

import ussoi.v1.Envelope;

/** The far end of a control socket. */
public interface Peer {
    void send(Envelope envelope);

    void close(int code, String reason);
}
