package com.github.nikipo.ussoi.tunnel;

import java.util.List;
import java.util.concurrent.Executor;

import ussoi.v1.IceCandidate;
import ussoi.v1.IceServer;

/**
 * The phone's end of one UDP connection to the server, used once. {@link WebRtcUdpPaths} makes the real ones. Its
 * owner calls all methods on one thread, on which it also gets all events.
 */
interface UdpPath extends SwitchedStream.Channel {

    /** Events of one path. None comes after {@link #close}. */
    interface Listener {
        /** The answer for the server. Comes before the candidates. */
        void onAnswer(String sdp);

        void onLocalCandidate(IceCandidate candidate);

        /** Packets can be sent. */
        void onOpen();

        void onPacket(byte[] packet);

        /** Whether the way goes through a TURN server. Comes again when it changes. */
        void onRelayed(boolean relayed);

        /** It could not be opened, or was lost for good. */
        void onEnd();
    }

    /** Makes paths. */
    interface Factory {
        /**
         * Starts to connect and returns soon.
         *
         * @param thread     the owner's thread, for the events
         * @param iceServers STUN and TURN servers with their login: never log them
         * @param relayOnly  use a TURN server also where a direct way exists
         */
        UdpPath open(Executor thread, List<IceServer> iceServers, boolean relayOnly, String offerSdp,
                     Listener listener);
    }

    /** Takes an address of the server. */
    void addCandidate(IceCandidate candidate);

    void close();
}
