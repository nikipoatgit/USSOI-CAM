package ussoi.tunnel;

import java.util.List;

/** Opens the server's end of the UDP path of a tunnel. {@link WebRtcUdpConnector} is the real one. */
public interface UdpConnector extends AutoCloseable {

    /** One try to connect, used once. Its methods return at once and may be called from any thread. */
    interface Connection extends SwitchedStream.Channel {
        /** Takes the answer of the phone to the offer. */
        void answer(String sdp);

        /** Takes an address where the phone may be reached. */
        void remoteCandidate(String candidate, String mid);

        /** Ends the connection. Nothing is reported afterwards, except what is already on its way. */
        void close();
    }

    /** What happens to a connection. Called on threads of the library, which must not be blocked. */
    interface Events {
        /** The description for the phone. Comes first, and once. */
        void onOffer(String sdp);

        void onLocalCandidate(String candidate, String mid);

        void onOpen();

        void onPacket(byte[] packet);

        /** It could not be opened, or was lost for good. */
        void onEnd();
    }

    /** True if UDP works on this computer. If not, {@link #open} must not be called. */
    boolean available();

    /**
     * Starts a connection and returns at once.
     *
     * @param iceServers addresses for libdatachannel, those of TURN servers with their login: never log them
     */
    Connection open(List<String> iceServers, Events events);

    /** Ends the thread. Open connections end with the process. */
    @Override
    void close();
}
