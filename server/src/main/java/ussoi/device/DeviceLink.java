package ussoi.device;

/**
 * State machine of the control connection of a phone: is the phone there? It only does the transitions. Its owner,
 * {@link DeviceSession}, acts on them and calls it on its own event loop.
 */
final class DeviceLink {
    enum State {
        /** No control socket is open. */
        OFFLINE,
        /** The socket is open, but DeviceHello is not yet received. */
        GREETING,
        /** DeviceHello is received. All messages of the phone count. */
        READY
    }

    /** What can happen to the connection: the socket opened, DeviceHello came, or the socket closed. */
    enum Event { CONNECTED, HELLO, DISCONNECTED }

    private State state = State.OFFLINE;

    State state() {
        return state;
    }

    /** True as soon as the socket is open, also before DeviceHello. */
    boolean online() {
        return state != State.OFFLINE;
    }

    /**
     * Applies an event.
     *
     * @return false if the event makes no sense in this state and was ignored
     */
    boolean on(Event event) {
        State next = switch (event) {
            case CONNECTED -> State.GREETING;  // also from GREETING and READY: a newer connection replaces the old
            case HELLO -> online() ? State.READY : null;
            case DISCONNECTED -> online() ? State.OFFLINE : null;
        };
        if (next == null) return false;
        state = next;
        return true;
    }
}
