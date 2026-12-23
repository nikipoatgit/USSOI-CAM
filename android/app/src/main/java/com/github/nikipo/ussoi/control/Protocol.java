package com.github.nikipo.ussoi.control;

import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Ok;
import ussoi.v1.Response;

/** Shared pieces of the wire contract in proto/README.md. */
public final class Protocol {

    public static final int VERSION = 3;

    private Protocol() {
    }

    public static Response ok() {
        return Response.newBuilder().setOk(Ok.getDefaultInstance()).build();
    }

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

    public static Error errorOf(ErrorCode code, String message) {
        return Error.newBuilder().setCode(code).setMessage(message).build();
    }

    /** @param requestId the request that led to it, or empty */
    public static DeviceEvent warning(String component, String requestId, String message) {
        return DeviceEvent.newBuilder()
                .setAtMs(System.currentTimeMillis())
                .setLevel(DeviceEvent.Level.LEVEL_WARN)
                .setComponent(component)
                .setRequestId(requestId)
                .setMessage(message)
                .build();
    }
}
