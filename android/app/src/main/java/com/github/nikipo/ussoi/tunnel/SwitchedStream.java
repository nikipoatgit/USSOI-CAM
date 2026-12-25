package com.github.nikipo.ussoi.tunnel;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.ThreadLocalRandom;

/**
 * One end of a byte stream that may use two paths, UDP and WebSocket, and changes between them without losing or
 * repeating a byte. Both paths stay open and are tested all the time; the bytes take one of them. The packets are
 * described in proto/README.md, "Serial tunnels". The server has the same class.
 *
 * <p>Pure logic without threads or timers: {@link SwitchedConnection} calls all methods on one thread and gives the time in
 * milliseconds of any clock that only goes forward. The listener is called on the same thread and may call back.
 */
final class SwitchedStream {
    /** The two paths. UDP is preferred while it works. */
    enum Path { UDP, WEBSOCKET }

    /** A connection that carries whole packets in their order. */
    interface Channel {
        /** Queues a packet and returns at once. If it cannot, the owner notices the end of the connection by itself. */
        void send(byte[] packet);
    }

    /** Hears what comes out of the stream. */
    interface Listener {
        /** The next bytes of the other end. */
        void onBytes(byte[] bytes);

        /** @param path the way the bytes take from now on, or null while no path works */
        void onActivePath(Path path);

        /** The other end started anew and no longer knows this stream, so it cannot go on. */
        void onForgotten();
    }

    /** How often {@link #tick} must be called. */
    static final long TICK_MS = 250;
    /** A path that answers nothing for this long is not used. A WebSocket recovers from more by itself. */
    static final long UDP_SILENCE_MS = 2_000;
    static final long WEBSOCKET_SILENCE_MS = 6_000;
    /** UDP must answer for this long before the bytes come back to it from a WebSocket that works. */
    static final long UDP_STABLE_MS = 3_000;
    /** Most bytes in one packet. */
    static final int MAX_DATA = 8 * 1024;

    /** Most bytes kept while paused. The other end sends less than that without an acknowledgement. */
    private static final int MAX_HELD = 2 * 1024 * 1024;

    static final byte DATA = 1;
    static final byte ACK = 2;
    static final byte PING = 3;
    static final byte PONG = 4;
    static final byte HELLO = 5;
    /** Type and one number of 8 bytes, at the start of every packet. */
    private static final int HEADER = 9;
    /** So many bytes are acknowledged at once. Fewer wait for the next tick. */
    private static final int ACK_AT_ONCE = 4 * 1024;

    /** Bytes that the other end has not acknowledged. */
    private static final class Chunk {
        final long offset;
        final byte[] bytes;

        Chunk(long offset, byte[] bytes) {
            this.offset = offset;
            this.bytes = bytes;
        }

        long end() {
            return offset + bytes.length;
        }
    }

    /** One open connection and how well it answers. */
    private static final class Slot {
        final Channel channel;
        long lastAnswer;
        /** Since when it answers without a longer silence. Only valid while {@link #answering}. */
        long answeringSince;
        boolean answering;

        Slot(Channel channel) {
            this.channel = channel;
        }
    }

    private final Listener listener;
    /** Names this end. Another number from the same peer means that it lost its memory. */
    private final long instance = 1 + (ThreadLocalRandom.current().nextLong() >>> 2);
    private long peerInstance;
    private final Slot[] slots = new Slot[Path.values().length];
    private Path active;

    /** Sent or waiting for a path, the oldest first. */
    private final Deque<Chunk> unacknowledged = new ArrayDeque<>();
    /** Offset of the next new byte. */
    private long nextOffset;
    private long acknowledged;

    /** Offset of the byte that must come next. */
    private long expected;
    /** All before this was given to the listener, and is acknowledged. */
    private long delivered;
    private long lastAckSent;
    /** Came while paused. */
    private final Deque<byte[]> held = new ArrayDeque<>();
    private boolean paused;
    /** Where the last data came from. Acknowledgements go back there, which shows that this path works. */
    private Slot ackSlot;
    /** Data came since the last acknowledgement, perhaps nothing new. */
    private boolean ackDue;
    private boolean pingThisTick = true;

    SwitchedStream(Listener listener) {
        this.listener = listener;
    }

    /** The way the bytes take now, or null while no path works. */
    Path activePath() {
        return active;
    }

    /** Bytes of {@link #write} that the other end has not confirmed yet. */
    long waitingBytes() {
        return nextOffset - acknowledged;
    }

    /** A connection opened. It replaces an older one of the same path and is used once it has answered. */
    void attach(Path path, Channel channel, long now) {
        slots[path.ordinal()] = new Slot(channel);
        channel.send(packet(HELLO, instance));
        channel.send(packet(PING, now));
        choose(now);
    }

    /** A connection ended. Ignored if it was replaced already. */
    void detach(Path path, Channel channel, long now) {
        Slot slot = slots[path.ordinal()];
        if (slot == null || slot.channel != channel) return;
        slots[path.ordinal()] = null;
        if (ackSlot == slot) ackSlot = null;
        choose(now);
    }

    /** Sends bytes to the other end, as soon as a path works. The caller limits {@link #waitingBytes}. */
    void write(byte[] bytes) {
        for (int at = 0; at < bytes.length; at += MAX_DATA) {
            Chunk chunk = new Chunk(nextOffset, Arrays.copyOfRange(bytes, at, Math.min(bytes.length, at + MAX_DATA)));
            unacknowledged.add(chunk);
            nextOffset = chunk.end();
            if (active != null) slots[active.ordinal()].channel.send(data(chunk));
        }
    }

    /** While paused nothing is given to the listener, and nothing new is acknowledged, so the other end slows down. */
    void setPaused(boolean paused) {
        if (this.paused == paused) return;
        this.paused = paused;
        deliver();
    }

    /** Handles a packet. Those of a replaced connection and those that make no sense are ignored. */
    void received(Path path, Channel channel, byte[] packet, long now) {
        Slot slot = slots[path.ordinal()];
        if (slot == null || slot.channel != channel || packet.length < HEADER) return;
        ByteBuffer in = ByteBuffer.wrap(packet);
        byte type = in.get();
        long number = in.getLong();
        switch (type) {
            case HELLO:
                if (peerInstance == 0) peerInstance = number;
                else if (peerInstance != number) listener.onForgotten();
                break;
            case PING:
                channel.send(packet(PONG, number));
                break;
            case PONG:
                answered(slot, now);
                break;
            case ACK:
                acknowledge(number);
                answered(slot, now);
                break;
            case DATA:
                accept(slot, number, Arrays.copyOfRange(packet, HEADER, packet.length));
                break;
            default:
        }
    }

    /** Tests the paths, sends what is due and leaves a path that went silent. Call it every {@link #TICK_MS}. */
    void tick(long now) {
        if (ackDue || delivered > lastAckSent) sendAck();
        if (pingThisTick) {
            for (Slot slot : slots) if (slot != null) slot.channel.send(packet(PING, now));
        }
        pingThisTick = !pingThisTick;
        expire(Path.UDP, UDP_SILENCE_MS, now);
        expire(Path.WEBSOCKET, WEBSOCKET_SILENCE_MS, now);
        choose(now);
    }

    private void expire(Path path, long limit, long now) {
        Slot slot = slots[path.ordinal()];
        if (slot != null && now - slot.lastAnswer > limit) slot.answering = false;
    }

    private void answered(Slot slot, long now) {
        if (!slot.answering) slot.answeringSince = now;
        slot.answering = true;
        slot.lastAnswer = now;
        choose(now);
    }

    /** Whether a connection of this path is open and answers. */
    boolean works(Path path) {
        Slot slot = slots[path.ordinal()];
        return slot != null && slot.answering;
    }

    /** Changes the path if the other one is better. */
    private void choose(long now) {
        Path next;
        if (!works(Path.UDP)) {
            next = works(Path.WEBSOCKET) ? Path.WEBSOCKET : null;
        } else if (active == Path.WEBSOCKET && works(Path.WEBSOCKET)
                && now - slots[Path.UDP.ordinal()].answeringSince < UDP_STABLE_MS) {
            next = Path.WEBSOCKET;
        } else {
            next = Path.UDP;
        }
        if (next == active) return;
        active = next;
        // Each path keeps its own order, so starting at the first unconfirmed byte leaves no gap. The other end
        // throws away what it has already.
        if (next != null) {
            Channel channel = slots[next.ordinal()].channel;
            for (Chunk chunk : unacknowledged) channel.send(data(chunk));
        }
        listener.onActivePath(next);
    }

    private void acknowledge(long offset) {
        if (offset <= acknowledged || offset > nextOffset) return;
        acknowledged = offset;
        while (!unacknowledged.isEmpty() && unacknowledged.peek().end() <= offset) unacknowledged.poll();
    }

    /** Takes the part of the data that is new. After a gap nothing can be used: the sender will start again there. */
    private void accept(Slot slot, long offset, byte[] bytes) {
        ackSlot = slot;
        ackDue = true;
        long end = offset + bytes.length;
        if (offset < 0 || offset > expected || end <= expected || end - delivered > MAX_HELD) return;
        held.add(offset == expected ? bytes : Arrays.copyOfRange(bytes, (int) (expected - offset), bytes.length));
        expected = end;
        deliver();
        if (delivered - lastAckSent >= ACK_AT_ONCE) sendAck();
    }

    private void deliver() {
        while (!paused && !held.isEmpty()) {
            byte[] bytes = held.poll();
            delivered += bytes.length;
            listener.onBytes(bytes);  // may pause
        }
    }

    private void sendAck() {
        if (ackSlot == null) return;
        lastAckSent = delivered;
        ackDue = false;
        ackSlot.channel.send(packet(ACK, delivered));
    }

    private static byte[] packet(byte type, long number) {
        return ByteBuffer.allocate(HEADER).put(type).putLong(number).array();
    }

    private static byte[] data(Chunk chunk) {
        return ByteBuffer.allocate(HEADER + chunk.bytes.length).put(DATA).putLong(chunk.offset).put(chunk.bytes).array();
    }
}
