package com.github.nikipo.ussoi.media;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/** A failure with a message the operator can read. */
public final class MediaException extends Exception {
    private final ErrorCode code;

    public MediaException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public MediaException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Error toProto() {
        return error(code, getMessage());
    }

    public static Error error(ErrorCode code, String message) {
        return Error.newBuilder().setCode(code).setMessage(message).build();
    }
}
