package com.github.nikipo.ussoi.browse;

import com.google.protobuf.ByteString;
import com.google.protobuf.MessageLite;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import ussoi.v1.BrowseReply;

/**
 * Sends a long list in replies that are small enough for one message each. With a known fingerprint the list is read to
 * its end first, and not sent at all if it is still the same.
 */
final class Parts<T extends MessageLite> {

    static final int MAX_ENTRIES = 200;
    private static final int MAX_BYTES = 128 * 1024;
    private static final int FINGERPRINT_BYTES = 16;

    private final BrowseSource.Sink sink;
    private final Function<List<T>, BrowseReply.Builder> wrap;
    private final List<T> waiting = new ArrayList<>();
    private final List<T> held = new ArrayList<>();
    private final ByteString known;
    private final MessageDigest digest;
    private ByteString fingerprint = ByteString.EMPTY;
    private int bytes;

    Parts(BrowseSource.Sink sink, Function<List<T>, BrowseReply.Builder> wrap) {
        this(sink, null, wrap);
    }

    /** @param known what the server has, empty for nothing */
    Parts(BrowseSource.Sink sink, ByteString known, Function<List<T>, BrowseReply.Builder> wrap) {
        this.sink = sink;
        this.known = known;
        this.wrap = wrap;
        try {
            digest = known == null ? null : MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    void add(T entry) throws IOException, InterruptedException {
        if (digest == null) {
            put(entry);
            return;
        }
        digest.update(entry.toByteArray());
        digest.update((byte) 0);
        held.add(entry);
    }

    private void put(T entry) throws IOException, InterruptedException {
        int size = entry.getSerializedSize();
        if (waiting.size() == MAX_ENTRIES || !waiting.isEmpty() && bytes + size > MAX_BYTES) send(false);
        waiting.add(entry);
        bytes += size;
    }

    void finish() throws IOException, InterruptedException {
        if (digest != null) {
            fingerprint = ByteString.copyFrom(digest.digest(), 0, FINGERPRINT_BYTES);
            if (fingerprint.equals(known)) {
                sink.send(BrowseReply.newBuilder().setUnchanged(true).setFingerprint(fingerprint), true);
                return;
            }
            for (T entry : held) put(entry);
        }
        send(true);
    }

    private void send(boolean last) throws IOException, InterruptedException {
        BrowseReply.Builder part = wrap.apply(waiting);
        if (last) part.setFingerprint(fingerprint);
        sink.send(part, last);
        waiting.clear();
        bytes = 0;
    }
}
