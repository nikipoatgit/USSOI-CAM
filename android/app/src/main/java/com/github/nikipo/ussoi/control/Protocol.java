package com.github.nikipo.ussoi.control;

import com.github.nikipo.ussoi.BuildConfig;

import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Ok;
import ussoi.v1.Response;

/** Shared pieces of the wire contract in proto/README.md: the version, and builders for common answers and events. */
public final class Protocol {

    /** The protocol version this app speaks. The server decides whether it still understands it. */
    public static final int VERSION = BuildConfig.PROTOCOL_VERSION;

    private Protocol() {
    }

    /** The answer for work that is done, not only accepted. */
    public static Response ok() {
        return Response.newBuilder().setOk(Ok.getDefaultInstance()).build();
    }

    /** @param message what went wrong, in plain words for the operator; never secrets or personal data */
    public static Response error(ErrorCode code, String message) {
        return error(errorOf(code, message));
    }

    public static Response error(Error error) {
        return Response.newBuilder().setError(error).build();
    }

    /** For a bug in the app. Log the cause where it was caught. */
    static Response internalError() {
        return error(ErrorCode.ERROR_CODE_INTERNAL, "The phone app had an internal error. Its log has the details.");
    }

    /** @param message what went wrong, in plain words for the operator; never secrets or personal data */
    public static Error errorOf(ErrorCode code, String message) {
        return Error.newBuilder().setCode(code).setMessage(message).build();
    }

    /**
     * An event about a problem that no answer can report. Its time is the present.
     *
     * @param component the part of the app it comes from, for example {@code "tunnel"}
     * @param requestId the request that led to it, or empty
     * @param message   plain words for the operator; viewers see it too
     */
    public static DeviceEvent warning(String component, String requestId, String message) {
        return DeviceEvent.newBuilder()
                .setTimestampMs(System.currentTimeMillis())
                .setLevel(DeviceEvent.Level.LEVEL_WARN)
                .setComponent(component)
                .setRequestId(requestId)
                .setMessage(message)
                .build();
    }
}
