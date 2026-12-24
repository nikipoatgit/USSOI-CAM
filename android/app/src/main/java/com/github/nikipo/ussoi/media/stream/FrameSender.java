package com.github.nikipo.ussoi.media.stream;

import java.nio.ByteBuffer;
import java.util.function.LongSupplier;

/**
 * Decides which frames go onto the data channel. It starts at a keyframe, and after any skipped frame it sends nothing
 * until the next keyframe, because deltas without their reference are useless.
 * {@link H264UdpPath} creates one for each data channel. Media thread only.
 */
final class FrameSender {
    /** Shortest time between two keyframe requests to the encoder. */
    static final long KEYFRAME_INTERVAL_MS = 250;
    /** How much video, as time at the current bitrate, may wait in the channel before frames are skipped. */
    private static final int MAX_BUFFERED_MS = 150;

    /** The part of a data channel that the sender needs. An interface, so that tests can replace it. */
    interface Channel {
        boolean isOpen();

        /** Bytes that were given to the channel and are not on the network yet. */
        long bufferedAmount();

        /**
         * Sends one packet. Must not keep the packet: its memory is used again for the next one.
         * @return false if the channel did not take it
         */
        boolean send(ByteBuffer packet);
    }

    private final Channel channel;
    private final Runnable keyframeRequest;
    private final LongSupplier clockMs;
    private final H264Packetizer packetizer = new H264Packetizer();
    private int bitrateBps;
    /** Deltas are of no use to the browser until the next keyframe. */
    private boolean needKeyframe = true;
    private boolean paused;
    /** Number of the next sent frame. Skipped frames get none. It wraps. */
    private int frameNumber;
    /** Bytes of the last keyframe while it may still be waiting in the channel. */
    private long keyframeBacklog;
    private long lastKeyframeRequestMs = -KEYFRAME_INTERVAL_MS;

    /**
     * @param keyframeRequest asks the encoder for a keyframe
     * @param clockMs a clock in milliseconds that never goes back
     * @param bitrateBps the current bitrate, from which the limit of waiting bytes follows
     */
    FrameSender(Channel channel, Runnable keyframeRequest, LongSupplier clockMs, int bitrateBps) {
        this.channel = channel;
        this.keyframeRequest = keyframeRequest;
        this.clockMs = clockMs;
        this.bitrateBps = bitrateBps;
    }

    /** Tells the sender the encoder's new bitrate, so that the limit of waiting bytes follows it. */
    void setBitrate(int bitrateBps) {
        this.bitrateBps = bitrateBps;
    }

    /** Stops or continues sending. After a pause it goes on with a keyframe. */
    void setPaused(boolean paused) {
        if (this.paused == paused) return;
        this.paused = paused;
        needKeyframe = true;
    }

    /** Tells the sender that a frame was lost before it got here, so the next one must be a keyframe. */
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

    /**
     * Sends a frame, or skips it when the channel is closed, paused or too full, or when a keyframe must come first.
     * @param frame one Annex-B access unit
     * @param captureEpochMs capture time in epoch milliseconds
     */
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
