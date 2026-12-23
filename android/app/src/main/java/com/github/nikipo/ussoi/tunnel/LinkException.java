package com.github.nikipo.ussoi.tunnel;

import java.io.IOException;

import ussoi.v1.ErrorCode;

/** Why a serial device could not be opened, in words for the operator. */
final class LinkException extends IOException {

    final ErrorCode code;

    LinkException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }
}
