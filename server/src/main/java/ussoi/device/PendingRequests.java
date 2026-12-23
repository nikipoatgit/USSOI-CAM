package ussoi.device;

import com.google.protobuf.ByteString;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Requests the phone has not answered. Two browsers may use the same request id, so the phone sees
 * "original~n", which is unique and still easy to find in the logs of all three sides.
 * Only one get_info at a time goes to the phone, and its answer is for everyone who asked meanwhile. Viewers may send
 * get_info, and so they can neither load the phone nor take the places of the operators' commands.
 */
final class PendingRequests {
    static final int MAX = 64;
    /** Commands of one user, and in the same way their get_info, on all their connections together. */
    static final int MAX_PER_USER = 8;
    static final String GET_INFO = "get_info";

    /** sealedIce is what the server adds to the Ok for a start_stream, otherwise empty. */
    record Pending(String peerId, String userId, String requestId, String command, ByteString sealedIce) {
        private boolean isInfo() {
            return command.equals(GET_INFO);
        }
    }

    /** forward is false if the answer to an earlier request will also answer this one. */
    record Added(String phoneId, boolean forward) {}

    private final Map<String, List<Pending>> byPhoneId = new HashMap<>();
    /** The get_info the phone is working on, or null. */
    private String infoId;
    private long next;

    /** Empty if too many are waiting. */
    Optional<Added> add(Pending pending) {
        long ofUser = byPhoneId.values().stream().flatMap(List::stream)
                .filter(p -> p.userId.equals(pending.userId) && p.isInfo() == pending.isInfo()).count();
        if (ofUser >= MAX_PER_USER) return Optional.empty();
        if (pending.isInfo() && infoId != null) {
            byPhoneId.get(infoId).add(pending);
            return Optional.of(new Added(infoId, false));
        }
        if (!pending.isInfo() && byPhoneId.size() - (infoId == null ? 0 : 1) >= MAX) return Optional.empty();
        String phoneId = pending.requestId + "~" + ++next;
        byPhoneId.put(phoneId, new ArrayList<>(List.of(pending)));
        if (pending.isInfo()) infoId = phoneId;
        return Optional.of(new Added(phoneId, true));
    }

    /**
     * Everyone who waits for this answer. Only the first call for an id gets them: the answer, the timeout or the
     * disconnect. Null if the id is not known.
     */
    List<Pending> take(String phoneId) {
        if (phoneId.equals(infoId)) infoId = null;
        return byPhoneId.remove(phoneId);
    }

    List<Pending> takeAll() {
        List<Pending> all = byPhoneId.values().stream().flatMap(List::stream).toList();
        byPhoneId.clear();
        infoId = null;
        return all;
    }

    void dropPeer(String peerId) {
        byPhoneId.values().forEach(waiting -> waiting.removeIf(p -> p.peerId.equals(peerId)));
        // The phone still works on its get_info, so that one stays until it is answered or times out.
        byPhoneId.entrySet().removeIf(e -> e.getValue().isEmpty() && !e.getKey().equals(infoId));
    }

    static String originalId(String phoneId) {
        int mark = phoneId.lastIndexOf('~');
        return mark < 0 ? phoneId : phoneId.substring(0, mark);
    }
}
