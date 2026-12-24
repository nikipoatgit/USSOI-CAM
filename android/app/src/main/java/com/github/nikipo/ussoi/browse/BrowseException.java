package com.github.nikipo.ussoi.browse;

import java.io.IOException;

import ussoi.v1.ErrorCode;

/**
 * Why something cannot be shown or downloaded, in words for the admin.
 * The message is sent to the browser as it is, so it must not hold paths or other data of the phone.
 */
final class BrowseException extends IOException {

    /** Sent to the browser together with the message. */
    final ErrorCode code;

    BrowseException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }
}
