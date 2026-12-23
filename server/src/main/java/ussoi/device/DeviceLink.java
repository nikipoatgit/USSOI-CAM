package ussoi.device;

/** Is the phone there? Transitions only; the owner acts on them. */
final class DeviceLink {
    enum State {
        OFFLINE,
        GREETING,  // socket open, DeviceHello not yet received
        READY
    }

    enum Event { CONNECTED, HELLO, DISCONNECTED }

    private State state = State.OFFLINE;

    State state() {
        return state;
    }

    boolean online() {
        return state != State.OFFLINE;
    }

    /** False if the event makes no sense in this state and was ignored. */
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
