package com.github.nikipo.ussoi.media.stream;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Splits one Annex-B access unit into the data-channel packets described in proto/README.md. */
final class H264Packetizer {
    static final int MAX_PACKET = 1200;
    static final int HEADER = 16;
    private static final int MAX_PAYLOAD = MAX_PACKET - HEADER;
    private static final int MAX_PACKETS = 0xFFFF;
    private static final byte VERSION = 1;
    private static final byte FLAG_KEYFRAME = 1;

    private H264Packetizer() {
    }

    static List<ByteBuffer> split(byte[] frame, boolean keyframe, int frameNumber, long captureEpochMs) {
        int count = (frame.length + MAX_PAYLOAD - 1) / MAX_PAYLOAD;
        if (count == 0 || count > MAX_PACKETS) {
            throw new IllegalArgumentException("Frame of " + frame.length + " bytes cannot be sent");
        }
        List<ByteBuffer> packets = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int offset = index * MAX_PAYLOAD;
            int length = Math.min(MAX_PAYLOAD, frame.length - offset);
            // Direct, because the WebRTC library reads the memory natively.
            ByteBuffer packet = ByteBuffer.allocateDirect(HEADER + length);
            packet.put(VERSION);
            packet.put(keyframe ? FLAG_KEYFRAME : 0);
            packet.putShort((short) index);
            packet.putShort((short) count);
            packet.putInt(frameNumber);
            packet.putShort((short) (captureEpochMs >>> 32));
            packet.putInt((int) captureEpochMs);
            packet.put(frame, offset, length);
            packet.flip();
            packets.add(packet);
        }
        return packets;
    }
}
