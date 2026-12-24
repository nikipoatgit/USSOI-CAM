package com.github.nikipo.ussoi.browse;

import java.io.IOException;

import ussoi.v1.ErrorCode;

/** Why something cannot be shown or downloaded, in words for the admin. */
final class BrowseException extends IOException {

    final ErrorCode code;

    BrowseException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }
}
