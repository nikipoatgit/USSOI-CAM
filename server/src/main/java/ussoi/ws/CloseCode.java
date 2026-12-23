package ussoi.ws;

/** WebSocket close codes from proto/README.md, and the standard ones this server uses. */
public final class CloseCode {
    public static final int NORMAL = 1000;
    public static final int GOING_AWAY = 1001;
    public static final int PROTOCOL_ERROR = 1002;
    /** Connect again, to be checked again. */
    public static final int CHECK_AGAIN = 1012;
    public static final int TOO_SLOW = 1013;
    public static final int LOGIN_AGAIN = 4401;
    public static final int UNKNOWN_TARGET = 4404;
    public static final int HEARTBEAT_LOST = 4408;
    public static final int REPLACED = 4409;
    public static final int WRONG_VERSION = 4426;

    private CloseCode() {}
}
