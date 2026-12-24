package ussoi.device;

import com.google.protobuf.ByteString;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Requests of browsers that the phone has not answered. Two browsers may use the same request id, so the phone sees
 * "original~n", which is unique and still easy to find in the logs of all three sides.
 *
 * <p>Only one get_device_info at a time goes to the phone, and its answer is for everyone who asked meanwhile. Viewers
 * may send get_device_info, and so they can neither load the phone nor take the places of the operators' commands.
 *
 * <p>It is not safe for several threads. {@link DeviceSession} uses it on its event loop and does the timeouts.
 */
final class PendingRequests {
    /** Most commands that may wait for one phone. The get_device_info does not count. */
    static final int MAX = 64;
    /**
     * Most waiting commands of one user, on all their connections together. Their get_device_info have a limit of the
     * same size.
     */
    static final int MAX_PER_USER = 8;
    /** Name of the only command that viewers may send. */
    static final String GET_DEVICE_INFO = "get_device_info";

    /**
     * One request of one browser.
     *
     * @param requestId the id that the browser chose
     * @param command the name from {@link DeviceSession#commandName}
     * @param sealedIceServers what the server adds to the Ok for a start_stream, otherwise empty
     */
    record Pending(String peerId, String userId, String requestId, String command, ByteString sealedIceServers) {
        private boolean isInfo() {
            return command.equals(GET_DEVICE_INFO);
        }
    }

    /**
     * A request that was accepted.
     *
     * @param phoneId the request id to use towards the phone
     * @param forward false if the answer to an earlier request will also answer this one
     */
    record Added(String phoneId, boolean forward) {}

    /** Who waits, by the id that the phone sees. Only a get_device_info can have more than one, or none. */
    private final Map<String, List<Pending>> byPhoneId = new HashMap<>();
    /** The id of the get_device_info the phone is working on, or {@code null}. */
    private String infoId;
    /** Counter that makes the ids for the phone unique. */
    private long next;

    /**
     * Adds a request. The caller sends it to the phone only if {@link Added#forward} is true.
     *
     * @return empty if too many are waiting
     */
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
     * Removes a request and gives everyone who waits for its answer. Only the first call for an id gets them: the
     * answer, the timeout or the disconnect.
     *
     * @return {@code null} if the id is not known or was taken already
     */
    List<Pending> take(String phoneId) {
        if (phoneId.equals(infoId)) infoId = null;
        return byPhoneId.remove(phoneId);
    }

    /** Removes all requests and gives everyone who waited. */
    List<Pending> takeAll() {
        List<Pending> all = byPhoneId.values().stream().flatMap(List::stream).toList();
        byPhoneId.clear();
        infoId = null;
        return all;
    }

    /** Forgets the requests of a browser that left. */
    void dropPeer(String peerId) {
        byPhoneId.values().forEach(waiting -> waiting.removeIf(p -> p.peerId.equals(peerId)));
        // The phone still works on its get_device_info, so that one stays until it is answered or times out.
        byPhoneId.entrySet().removeIf(e -> e.getValue().isEmpty() && !e.getKey().equals(infoId));
    }

    /**
     * Gives the request id that the browser chose.
     *
     * @param phoneId an id as the phone sees it. Without a mark it is returned as it is
     */
    static String originalId(String phoneId) {
        int mark = phoneId.lastIndexOf('~');
        return mark < 0 ? phoneId : phoneId.substring(0, mark);
    }
}
