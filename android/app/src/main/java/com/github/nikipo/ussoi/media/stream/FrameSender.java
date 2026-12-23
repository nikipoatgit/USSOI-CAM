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
    /** At low bitrates one keyframe exceeds 150 ms, and skipping after each one would never end. */
    static final long MIN_BUFFER_LIMIT = 64_000;

    interface Channel {
        boolean isOpen();

        long bufferedAmount();

        boolean send(ByteBuffer packet);
    }

    private final Channel channel;
    private final Runnable keyframeRequest;
    private final LongSupplier clockMs;
    private int bitrateBps;
    private boolean needKeyframe = true;
    private boolean paused;
    private int frameNumber;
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
        if (channel.bufferedAmount() > Math.max(MIN_BUFFER_LIMIT, (long) bitrateBps * MAX_BUFFERED_MS / 8_000)) {
            needKeyframe = true;
            return;
        }
        if (needKeyframe && !keyframe) {
            requestKeyframe();
            return;
        }
        needKeyframe = false;
        for (ByteBuffer packet : H264Packetizer.split(frame, keyframe, frameNumber++, captureEpochMs)) {
            if (!channel.send(packet)) {
                needKeyframe = true;
                return;
            }
        }
    }
}
