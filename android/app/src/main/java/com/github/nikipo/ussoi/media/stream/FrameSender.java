package com.github.nikipo.ussoi.media.stream;

import java.nio.ByteBuffer;
import java.util.function.LongSupplier;

/**
 * Decides which frames go onto the data channel. It starts at a keyframe, and after any skipped frame
 * it sends nothing until the next keyframe, because deltas without their reference are useless.
 */
final class FrameSender {
    static final long KEYFRAME_INTERVAL_MS = 250;
    private static final int MAX_BUFFERED_MS = 150;

    interface Channel {
        boolean isOpen();

        long bufferedAmount();

        /** Must not keep the packet: its memory is used again for the next one. */
        boolean send(ByteBuffer packet);
    }

    private final Channel channel;
    private final Runnable keyframeRequest;
    private final LongSupplier clockMs;
    private final H264Packetizer packetizer = new H264Packetizer();
    private int bitrateBps;
    private boolean needKeyframe = true;
    private boolean paused;
    private int frameNumber;
    /** Size of the last keyframe while it may still be waiting in the channel. */
    private long keyframeBacklog;
    private long lastKeyframeRequestMs = -KEYFRAME_INTERVAL_MS;

    FrameSender(Channel channel, Runnable keyframeRequest, LongSupplier clockMs, int bitrateBps) {
        this.channel = channel;
        this.keyframeRequest = keyframeRequest;
        this.clockMs = clockMs;
        this.bitrateBps = bitrateBps;
    }

    void setBitrate(int bitrateBps) {
        this.bitrateBps = bitrateBps;
    }

    void setPaused(boolean paused) {
        if (this.paused == paused) return;
        this.paused = paused;
        needKeyframe = true;
    }

    /** A frame was lost before it got here. */
    void onFrameLost() {
        needKeyframe = true;
    }

    /** For the browser and for the sender itself. At most one request per interval reaches the encoder. */
    void requestKeyframe() {
        long now = clockMs.getAsLong();
        if (now - lastKeyframeRequestMs < KEYFRAME_INTERVAL_MS) return;
        lastKeyframeRequestMs = now;
        keyframeRequest.run();
    }

    void offer(byte[] frame, boolean keyframe, long captureEpochMs) {
        if (paused || !channel.isOpen()) {
            needKeyframe = true;
            return;
        }
        long buffered = channel.bufferedAmount();
        long limit = (long) bitrateBps * MAX_BUFFERED_MS / 8_000;
        if (buffered <= limit) keyframeBacklog = 0;
        // One keyframe can exceed the limit by itself. Skipping because of it would only cause the next keyframe.
        if (buffered > limit + (keyframe ? 0 : keyframeBacklog)) {
            needKeyframe = true;
            return;
        }
        if (needKeyframe && !keyframe) {
            requestKeyframe();
            return;
        }
        needKeyframe = false;
        if (keyframe) keyframeBacklog = 0;
        int number = frameNumber++;
        int count = H264Packetizer.count(frame);
        for (int index = 0; index < count; index++) {
            ByteBuffer packet = packetizer.packet(frame, index, count, keyframe, number, captureEpochMs);
            if (keyframe) keyframeBacklog += packet.remaining();
            if (!channel.send(packet)) {
                needKeyframe = true;
                return;
            }
        }
    }
}
