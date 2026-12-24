package com.github.nikipo.ussoi.browse;

import com.google.protobuf.ByteString;
import com.google.protobuf.MessageLite;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import ussoi.v1.BrowseResponse;

/**
 * Sends a long list in responses that are small enough for one message each. With a known fingerprint the list is read
 * to its end first, and not sent at all if it is still the same.
 * Used once: {@link #add} each entry, then {@link #finish}. If the list is given up halfway, {@link #finish} is not
 * called.
 *
 * @param <T> kind of entry
 */
final class ChunkedListSender<T extends MessageLite> {

    /** Entries in one response. */
    static final int MAX_ENTRIES = 200;
    /** Size of the entries in one response, unless a single entry is larger. */
    private static final int MAX_BYTES = 128 * 1024;
    /** The start of the SHA-256 hash is enough to notice a change. */
    private static final int FINGERPRINT_BYTES = 16;

    private final BrowseSource.Sink sink;
    private final Function<List<T>, BrowseResponse.Builder> wrap;
    /** The next response. */
    private final List<T> waiting = new ArrayList<>();
    /** The whole list, until its fingerprint is known. Not used without one. */
    private final List<T> held = new ArrayList<>();
    /** Null if this list has no fingerprint. */
    private final ByteString knownFingerprint;
    private final MessageDigest digest;
    private ByteString fingerprint = ByteString.EMPTY;
    /** Size of {@link #waiting}. */
    private int bytes;

    /**
     * For a list without a fingerprint. It is sent while it is read.
     *
     * @param wrap puts entries into a response; must not keep the list, which is used again
     */
    ChunkedListSender(BrowseSource.Sink sink, Function<List<T>, BrowseResponse.Builder> wrap) {
        this(sink, null, wrap);
    }

    /**
     * For a list with a fingerprint.
     *
     * @param knownFingerprint fingerprint of what the server has, empty for nothing
     * @param wrap             puts entries into a response; must not keep the list, which is used again
     */
    ChunkedListSender(BrowseSource.Sink sink, ByteString knownFingerprint,
                      Function<List<T>, BrowseResponse.Builder> wrap) {
        this.sink = sink;
        this.knownFingerprint = knownFingerprint;
        this.wrap = wrap;
        try {
            digest = knownFingerprint == null ? null : MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Takes the next entry. May send a response and wait for the network. */
    void add(T entry) throws IOException, InterruptedException {
        if (digest == null) {
            put(entry);
            return;
        }
        digest.update(entry.toByteArray());
        digest.update((byte) 0);
        held.add(entry);
    }

    /** Adds an entry to the next response. Sends the response first if it is full. */
    private void put(T entry) throws IOException, InterruptedException {
        int size = entry.getSerializedSize();
        if (waiting.size() == MAX_ENTRIES || !waiting.isEmpty() && bytes + size > MAX_BYTES) send(false);
        waiting.add(entry);
        bytes += size;
    }

    /** Sends the last response, also for an empty list. If nothing changed, it is the only one and says so. */
    void finish() throws IOException, InterruptedException {
        if (digest != null) {
            fingerprint = ByteString.copyFrom(digest.digest(), 0, FINGERPRINT_BYTES);
            if (fingerprint.equals(knownFingerprint)) {
                sink.send(BrowseResponse.newBuilder().setUnchanged(true).setFingerprint(fingerprint), true);
                return;
            }
            for (T entry : held) put(entry);
        }
        send(true);
    }

    private void send(boolean isLast) throws IOException, InterruptedException {
        BrowseResponse.Builder part = wrap.apply(waiting);
        if (isLast) part.setFingerprint(fingerprint);
        sink.send(part, isLast);
        waiting.clear();
        bytes = 0;
    }
}
