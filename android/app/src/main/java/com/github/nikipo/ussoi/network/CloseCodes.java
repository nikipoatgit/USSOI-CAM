package com.github.nikipo.ussoi.network;

/** WebSocket close codes from proto/README.md. */
public final class CloseCodes {

    /** Not a real code: the connection broke without one. */
    public static final int LOST = 0;
    /** Not a real code: there is no UDP path between phone and server. */
    public static final int NO_UDP_PATH = -1;
    /** Not a real code: the server cannot do what was asked, and another try does not help. */
    public static final int REFUSED = -2;
    /** A normal end. The app uses it to close its own sockets. */
    static final int NORMAL = 1000;
    /** The device token is not valid. Log in again. */
    public static final int TOKEN_INVALID = 4401;
    /** The server does not know this phone, tunnel or shell. */
    public static final int UNKNOWN = 4404;
    /** A newer connection took the place of this one. Do not reconnect. */
    public static final int REPLACED = 4409;
    /** App and server have versions that do not work together. Reconnect only now and then. */
    public static final int WRONG_VERSION = 4426;

    private CloseCodes() {
    }

    /**
     * The close code with the same meaning as an HTTP status, or {@link #LOST}. A proxy or the server may refuse the
     * upgrade instead of closing the socket.
     */
    static int fromHttpStatus(int status) {
        switch (status) {
            case 401:
                return TOKEN_INVALID;
            case 404:
                return UNKNOWN;
            case 426:
                return WRONG_VERSION;
            default:
                return LOST;
        }
    }
}
