package ussoi.http;

/**
 * Ends a request with a status and a message for the user. {@link Routes} turns it into a JSON error. It has no stack
 * trace, because it is an expected answer and not a fault.
 */
public final class ApiException extends RuntimeException {
    private final int status;

    /**
     * @param status HTTP status, 400 or higher
     * @param message plain sentence for the user, sent as it is
     */
    public ApiException(int status, String message) {
        super(message, null, false, false);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
