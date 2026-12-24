package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public class FrameSenderTest {
    private static final int BITRATE = 8_000_000; // 150 ms are 150,000 bytes

    private final List<String> sent = new ArrayList<>();
    private boolean open = true;
    private boolean accepts = true;
    private long buffered;
    private long now;
    private int keyframeRequests;

    private final FrameSender sender = new FrameSender(new FrameSender.Channel() {
        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public long bufferedAmount() {
            return buffered;
        }

        @Override
        public boolean send(ByteBuffer packet) {
            if (accepts) sent.add((packet.get(1) == 1 ? "K" : "D") + packet.getInt(6));
            packet.get(new byte[packet.remaining()]); // as the WebRTC library does
            return accepts;
        }
    }, () -> keyframeRequests++, () -> now, BITRATE);

    private void key() {
        sender.offer(new byte[10], true, 0);
    }

    private void delta() {
        sender.offer(new byte[10], false, 0);
    }

    @Test
    public void startsAtAKeyframe() {
        delta();
        assertEquals(1, keyframeRequests);
        key();
        delta();
        assertEquals(List.of("K0", "D1"), sent);
    }

    @Test
    public void aNewBitrateDoesNotInterruptTheVideo() {
        key();
        sender.setBitrate(BITRATE / 2);
        sender.setPaused(false); // as with every step of the weak link control
        delta();
        assertEquals(List.of("K0", "D1"), sent);
        assertEquals(0, keyframeRequests);
    }

    @Test
    public void aPauseEndsWithAKeyframe() {
        key();
        sender.setPaused(true);
        delta();
        sender.setPaused(false);
        delta();
        key();
        assertEquals(List.of("K0", "K1"), sent);
        assertEquals(1, keyframeRequests);
    }

    @Test
    public void congestionSkipsToTheNextKeyframe() {
        key();
        buffered = 150_027; // the limit and the 26 bytes of the keyframe, plus one
        delta();
        key();
        buffered = 0;
        delta();
        assertEquals(1, keyframeRequests);
        key();
        delta();
        assertEquals(List.of("K0", "K1", "D2"), sent);
    }

    @Test
    public void aLargeKeyframeMayDrainButDeltasMayNotPileUp() {
        sender.setBitrate(500_000); // 150 ms are 9,375 bytes
        sender.offer(new byte[1_000], true, 0); // one packet of 1,016 bytes
        buffered = 9_375 + 1_016;
        delta();
        buffered++;
        delta();
        assertEquals(List.of("K0", "D1"), sent);

        buffered = 0;
        key();
        delta();
        buffered = 9_376 + 26;
        delta();
        assertEquals(List.of("K0", "D1", "K2", "D3"), sent);
    }

    @Test
    public void afterTheKeyframeHasDrainedOnlyTheLimitCounts() {
        sender.setBitrate(500_000);
        sender.offer(new byte[1_000], true, 0);
        delta();
        buffered = 9_376;
        delta();
        assertEquals(List.of("K0", "D1"), sent);
    }

    @Test
    public void everyPacketOfALargeKeyframeCountsAsBacklog() {
        sender.setBitrate(500_000);
        sender.offer(new byte[3_000], true, 0); // three packets, 3,048 bytes
        buffered = 9_375 + 3_048;
        delta();
        buffered++;
        delta();
        assertEquals(List.of("K0", "K0", "K0", "D1"), sent);
    }

    @Test
    public void keyframeRequestsAreLimited() {
        sender.requestKeyframe();
        now = 249;
        sender.requestKeyframe();
        assertEquals(1, keyframeRequests);
        now = 250;
        sender.requestKeyframe();
        assertEquals(2, keyframeRequests);
    }

    @Test
    public void lossPauseAndRefusedPacketsAllNeedAKeyframe() {
        key();
        sender.onFrameLost();
        delta();
        key();
        sender.setPaused(true);
        key();
        sender.setPaused(false);
        delta();
        key();
        accepts = false;
        delta();
        accepts = true;
        delta();
        open = false;
        key();
        open = true;
        delta();
        assertEquals(List.of("K0", "K1", "K2"), sent);
    }
}
