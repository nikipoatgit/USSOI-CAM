package com.github.nikipo.ussoi.media;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * A failure with a message the operator can read.
 * The message goes to browsers as it is, so it is plain English and holds no secrets. Technical details belong in the
 * cause.
 */
public final class MediaException extends Exception {
    private final ErrorCode code;

    public MediaException(ErrorCode code, String message) {
        this(code, message, null);
    }

    /** @param cause for the log only, or {@code null}. It is not sent */
    public MediaException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    /** Returns the code and message as the error to send. The cause is left out. */
    public Error toProto() {
        return error(code, getMessage());
    }

    /** Makes an error to send where nothing is thrown. */
    public static Error error(ErrorCode code, String message) {
        return Error.newBuilder().setCode(code).setMessage(message).build();
    }
}
