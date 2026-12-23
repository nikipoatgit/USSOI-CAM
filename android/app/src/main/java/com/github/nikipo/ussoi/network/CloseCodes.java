package com.github.nikipo.ussoi.network;

/** WebSocket close codes from proto/README.md. */
public final class CloseCodes {

    /** Not a real code: the connection broke without one. */
    static final int LOST = 0;
    static final int NORMAL = 1000;
    public static final int TOKEN_INVALID = 4401;
    public static final int UNKNOWN = 4404;
    public static final int REPLACED = 4409;
    public static final int WRONG_VERSION = 4426;

    private CloseCodes() {
    }

    /** A proxy or the server may refuse the upgrade instead of closing the socket. */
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
