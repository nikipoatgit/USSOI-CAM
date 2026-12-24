package com.github.nikipo.ussoi.media.stream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class PacketTest {

    @Test
    public void headerMatchesTheContractByteForByte() {
        ByteBuffer packet = new H264Packetizer().packet(new byte[]{9, 8}, 0, 1, true, 0xA1B2C3D4, 0x0198_7654_3210L);
        byte[] bytes = new byte[packet.remaining()];
        packet.get(bytes);
        assertArrayEquals(new byte[]{1, 1, 0, 0, 0, 1, (byte) 0xA1, (byte) 0xB2, (byte) 0xC3, (byte) 0xD4,
                0x01, (byte) 0x98, 0x76, 0x54, 0x32, 0x10, 9, 8}, bytes);
    }

    @Test
    public void framesSplitAndRejoin() {
        H264Packetizer packetizer = new H264Packetizer(); // one for all, so nothing of an earlier packet may show
        for (int size : new int[]{1184 * 300 + 7, 1, 1183, 1184, 1185}) {
            byte[] frame = new byte[size];
            new Random(size).nextBytes(frame);
            int count = H264Packetizer.count(frame);
            assertEquals((size + 1183) / 1184, count);
            ByteArrayOutputStream joined = new ByteArrayOutputStream();
            for (int i = 0; i < count; i++) {
                ByteBuffer packet = packetizer.packet(frame, i, count, false, 5, 0);
                byte[] bytes = new byte[packet.remaining()];
                packet.get(bytes);
                ByteBuffer header = ByteBuffer.wrap(bytes);
                assertEquals(true, bytes.length <= 1200);
                assertEquals(0, header.get(1));
                assertEquals(i, header.getShort(2) & 0xFFFF);
                assertEquals(count, header.getShort(4) & 0xFFFF);
                joined.write(bytes, 16, bytes.length - 16);
            }
            assertArrayEquals(frame, joined.toByteArray());
        }
        assertThrows(IllegalArgumentException.class, () -> H264Packetizer.count(new byte[0]));
    }

    @Test
    public void parameterSetsAreAddedOnlyWhenMissing() {
        byte[] sets = {0, 0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2};
        byte[] idr = {0, 0, 0, 1, 0x65, 3};
        byte[] full = H264Headers.withParameterSets(sets, idr);
        assertEquals(sets.length + idr.length, full.length);
        assertSame(full, H264Headers.withParameterSets(sets, full));
    }

    @Test
    public void earlyCandidatesWaitForTheDescription() {
        List<String> added = new ArrayList<>();
        PendingIceCandidates<String> ice = new PendingIceCandidates<>(added::add);
        ice.add("a");
        ice.add("b");
        assertEquals(List.of(), added);
        ice.release();
        ice.release();
        ice.add("c");
        assertEquals(List.of("a", "b", "c"), added);
    }

    @Test
    public void limiterReachesTheTargetRate() {
        assertEquals(30, accepted(240, 30), 1);
        assertEquals(24, accepted(30, 24), 1);
        assertEquals(60, accepted(60, 60), 0);
        assertEquals(30, accepted(30, 60), 0);
    }

    private static int accepted(int sourceFps, int targetFps) {
        FpsLimiter limiter = new FpsLimiter(targetFps);
        int count = 0;
        for (int i = 0; i < sourceFps; i++) {
            long jitter = i % 2 == 0 ? 400_000 : -400_000;
            if (limiter.accept(i * 1_000_000_000L / sourceFps + jitter)) count++;
        }
        return count;
    }

    @Test
    public void captureTimeWorksWithEitherCameraClock() {
        long mono = 5_000_000_000L;
        long boot = 90_000_000_000L;
        assertEquals(999_970, CaptureClock.epochMs(mono - 30_000_000, mono, boot, 1_000_000));
        assertEquals(999_970, CaptureClock.epochMs(boot - 30_000_000, mono, boot, 1_000_000));
    }

    @Test
    public void limiterGoesOnWhenTheNextCameraUsesAnEarlierClock() {
        FpsLimiter limiter = new FpsLimiter(30);
        assertTrue(limiter.accept(3_600_000_000_000L));
        assertTrue(limiter.accept(5_000_000_000L));
        assertFalse(limiter.accept(5_010_000_000L));
        assertTrue(limiter.accept(5_033_333_333L));
    }
}
