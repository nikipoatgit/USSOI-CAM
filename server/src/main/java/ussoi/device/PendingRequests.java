package ussoi.device;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Requests the phone has not answered. Two browsers may use the same request id, so the phone sees
 * "original~n", which is unique and still easy to find in the logs of all three sides.
 */
final class PendingRequests {
    static final int MAX = 64;

    record Pending(String peerId, String requestId, String command) {}

    private final Map<String, Pending> byPhoneId = new HashMap<>();
    private long next;

    /** The id to use towards the phone, or empty if too many are waiting. */
    Optional<String> add(Pending pending) {
        if (byPhoneId.size() >= MAX) return Optional.empty();
        String phoneId = pending.requestId + "~" + ++next;
        byPhoneId.put(phoneId, pending);
        return Optional.of(phoneId);
    }

    /** Only the first call for an id gets it: the answer, the timeout or the disconnect. */
    Optional<Pending> take(String phoneId) {
        return Optional.ofNullable(byPhoneId.remove(phoneId));
    }

    List<Pending> takeAll() {
        List<Pending> all = new ArrayList<>(byPhoneId.values());
        byPhoneId.clear();
        return all;
    }

    void dropPeer(String peerId) {
        byPhoneId.values().removeIf(p -> p.peerId.equals(peerId));
    }

    static String originalId(String phoneId) {
        int mark = phoneId.lastIndexOf('~');
        return mark < 0 ? phoneId : phoneId.substring(0, mark);
    }
}
