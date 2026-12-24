package com.github.nikipo.ussoi.media.stream;

import java.nio.ByteBuffer;

/**
 * Splits one Annex-B access unit into the data-channel packets described in proto/README.md.
 * Not thread-safe: all packets share one buffer.
 */
final class H264Packetizer {
    /** Largest packet in bytes, with its header. */
    static final int MAX_PACKET = 1200;
    /** Size of the packet header in bytes. */
    static final int HEADER = 16;
    private static final int MAX_PAYLOAD = MAX_PACKET - HEADER;
    /** The packet count has 16 bits in the header. */
    private static final int MAX_PACKETS = 0xFFFF;
    /** Version of the packet layout. The browser checks it. */
    private static final byte VERSION = 1;
    private static final byte FLAG_KEYFRAME = 1;

    /**
     * Used again for every packet. The channel is done with it when send returns, because the WebRTC library first
     * copies it into an array of its own. For the same reason it need not be a direct buffer.
     */
    private final ByteBuffer packet = ByteBuffer.allocate(MAX_PACKET);

    /**
     * Returns how many packets a frame needs.
     * @throws IllegalArgumentException if the frame is empty or needs more than 65535 packets
     */
    static int count(byte[] frame) {
        int count = (frame.length + MAX_PAYLOAD - 1) / MAX_PAYLOAD;
        if (count == 0 || count > MAX_PACKETS) {
            throw new IllegalArgumentException("Frame of " + frame.length + " bytes cannot be sent");
        }
        return count;
    }

    /**
     * Builds one packet of a frame.
     * @param index of the packet in the frame, from 0
     * @param count from {@link #count}
     * @param frameNumber goes up by one for each sent frame, and wraps
     * @param captureEpochMs capture time in epoch milliseconds, of which the lower 48 bits are sent
     * @return the packet, valid until the next call
     */
    ByteBuffer packet(byte[] frame, int index, int count, boolean keyframe, int frameNumber, long captureEpochMs) {
        int offset = index * MAX_PAYLOAD;
        packet.clear();
        packet.put(VERSION);
        packet.put(keyframe ? FLAG_KEYFRAME : 0);
        packet.putShort((short) index);
        packet.putShort((short) count);
        packet.putInt(frameNumber);
        packet.putShort((short) (captureEpochMs >>> 32));
        packet.putInt((int) captureEpochMs);
        packet.put(frame, offset, Math.min(MAX_PAYLOAD, frame.length - offset));
        packet.flip();
        return packet;
    }
}
