package ussoi.ws;

/** WebSocket close codes from proto/README.md, and the standard ones this server uses. */
public final class CloseCode {
    public static final int NORMAL = 1000;
    /** The server is stopping. */
    public static final int GOING_AWAY = 1001;
    /** The peer sent something that is not a valid message. */
    public static final int PROTOCOL_ERROR = 1002;
    /** Connect again, to be checked again. */
    public static final int CHECK_AGAIN = 1012;
    /** The peer does not read fast enough. */
    public static final int TOO_SLOW = 1013;
    /** The login or the device token is not valid or has ended. */
    public static final int LOGIN_AGAIN = 4401;
    /** The phone, tunnel or id does not exist, or the caller may not use it. */
    public static final int UNKNOWN_TARGET = 4404;
    /** Nothing came from the peer for {@link SocketHandler#SILENCE_LIMIT_S} seconds. */
    public static final int HEARTBEAT_LOST = 4408;
    /** A newer socket took the place of this one. */
    public static final int REPLACED = 4409;
    /** The peer speaks a version of the messages that this server does not, see {@link ussoi.Version}. */
    public static final int WRONG_VERSION = 4426;

    private CloseCode() {}
}
