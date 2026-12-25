package ussoi.tunnel;

import org.junit.jupiter.api.Test;
import ussoi.tunnel.SwitchedStream.Path;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Two streams joined by two fake paths, on a clock of its own. */
class SwitchedStreamTest {
    private long now = 1_000;

    private static final class End implements SwitchedStream.Listener {
        final SwitchedStream stream = new SwitchedStream(this);
        final ByteArrayOutputStream got = new ByteArrayOutputStream();
        final List<Path> paths = new ArrayList<>();
        boolean forgotten;

        @Override
        public void onBytes(byte[] bytes) {
            got.writeBytes(bytes);
        }

        @Override
        public void onActivePath(Path path) {
            paths.add(path);
        }

        @Override
        public void onForgotten() {
            forgotten = true;
        }
    }

    /** One connection. Packets wait in it until {@link #move}, and are lost with it. */
    private final class Wire {
        final Path path;
        final Deque<byte[]> toA = new ArrayDeque<>();
        final Deque<byte[]> toB = new ArrayDeque<>();
        final SwitchedStream.Channel atA = toB::add;
        final SwitchedStream.Channel atB = toA::add;
        boolean blocked;

        Wire(Path path) {
            this.path = path;
            a.stream.attach(path, atA, now);
            b.stream.attach(path, atB, now);
        }

        boolean move() {
            if (blocked) return false;
            boolean moved = false;
            for (byte[] p; (p = toB.poll()) != null; moved = true) b.stream.received(path, atB, p, now);
            for (byte[] p; (p = toA.poll()) != null; moved = true) a.stream.received(path, atA, p, now);
            return moved;
        }

        void close() {
            a.stream.detach(path, atA, now);
            b.stream.detach(path, atB, now);
        }
    }

    private final End a = new End();
    private final End b = new End();

    private void settle(Wire... wires) {
        for (boolean moved = true; moved; ) {
            moved = false;
            for (Wire wire : wires) moved |= wire.move();
        }
    }

    private void pass(long ms, Wire... wires) {
        for (long end = now + ms; now < end; ) {
            now += SwitchedStream.TICK_MS;
            a.stream.tick(now);
            b.stream.tick(now);
            settle(wires);
        }
    }

    @Test
    void prefersUdpOnceItIsStable() {
        Wire web = new Wire(Path.WEBSOCKET);
        settle(web);
        Wire udp = new Wire(Path.UDP);
        settle(web, udp);
        assertEquals(Path.WEBSOCKET, a.stream.activePath());
        pass(SwitchedStream.UDP_STABLE_MS + 500, web, udp);
        assertEquals(List.of(Path.WEBSOCKET, Path.UDP), a.paths);
        assertEquals(List.of(Path.WEBSOCKET, Path.UDP), b.paths);
    }

    @Test
    void aBlockedPathIsLeftAndComesBackWithoutLosingAByte() {
        Wire udp = new Wire(Path.UDP);
        Wire web = new Wire(Path.WEBSOCKET);
        settle(udp, web);
        assertEquals(Path.UDP, a.stream.activePath());
        a.stream.write(new byte[]{1, 2, 3});
        settle(udp, web);

        udp.blocked = true;  // open, but nothing arrives any more
        a.stream.write(new byte[]{4, 5});
        b.stream.write(new byte[]{9});
        pass(1_000, udp, web);
        assertArrayEquals(new byte[]{1, 2, 3}, b.got.toByteArray());
        pass(SwitchedStream.UDP_SILENCE_MS, udp, web);
        assertEquals(Path.WEBSOCKET, a.stream.activePath());
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5}, b.got.toByteArray());
        assertArrayEquals(new byte[]{9}, a.got.toByteArray());

        udp.blocked = false;  // what was stuck arrives late, and must not count twice
        pass(SwitchedStream.UDP_STABLE_MS - 1_000, udp, web);
        assertEquals(Path.WEBSOCKET, a.stream.activePath());
        pass(2_000, udp, web);
        assertEquals(Path.UDP, a.stream.activePath());
        a.stream.write(new byte[]{6});
        settle(udp, web);
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6}, b.got.toByteArray());
        assertArrayEquals(new byte[]{9}, a.got.toByteArray());
    }

    @Test
    void carriesEverythingOnceWhilePathsComeAndGo() {
        Random random = new Random(7);
        byte[] up = new byte[600_000];
        byte[] down = new byte[600_000];
        random.nextBytes(up);
        random.nextBytes(down);
        Wire udp = new Wire(Path.UDP);
        Wire web = new Wire(Path.WEBSOCKET);
        int sent = 0;
        while (sent < up.length) {
            int size = Math.min(1 + random.nextInt(9_000), up.length - sent);
            a.stream.write(Arrays.copyOfRange(up, sent, sent + size));
            b.stream.write(Arrays.copyOfRange(down, sent, sent + size));
            sent += size;
            switch (random.nextInt(8)) {
                case 0 -> udp.blocked = !udp.blocked;
                case 1 -> web.blocked = !web.blocked;
                case 2 -> {
                    udp.close();
                    udp = new Wire(Path.UDP);
                }
                case 3 -> {
                    web.close();
                    web = new Wire(Path.WEBSOCKET);
                }
                case 4 -> b.stream.setPaused(random.nextBoolean());
                default -> { }
            }
            if (random.nextBoolean()) pass(random.nextInt(4_000), udp, web);
        }
        udp.blocked = false;
        web.blocked = false;
        b.stream.setPaused(false);
        pass(10_000, udp, web);
        assertArrayEquals(up, b.got.toByteArray());
        assertArrayEquals(down, a.got.toByteArray());
        assertEquals(0, a.stream.waitingBytes());
        assertEquals(0, b.stream.waitingBytes());
        assertTrue(a.paths.size() > 10);
    }

    @Test
    void aPausedEndConfirmsNothingUntilItGoesOn() {
        Wire web = new Wire(Path.WEBSOCKET);
        settle(web);
        b.stream.setPaused(true);
        a.stream.write(new byte[20_000]);
        pass(1_000, web);
        assertEquals(0, b.got.size());
        assertEquals(20_000, a.stream.waitingBytes());
        b.stream.setPaused(false);
        pass(1_000, web);
        assertEquals(20_000, b.got.size());
        assertEquals(0, a.stream.waitingBytes());
    }

    @Test
    void noticesAnEndThatStartedAnew() {
        Wire web = new Wire(Path.WEBSOCKET);
        settle(web);
        web.close();
        assertNull(a.stream.activePath());
        End fresh = new End();
        List<byte[]> toA = new ArrayList<>();
        SwitchedStream.Channel atA = packet -> { };
        a.stream.attach(Path.WEBSOCKET, atA, now);
        fresh.stream.attach(Path.WEBSOCKET, toA::add, now);
        for (byte[] packet : toA) a.stream.received(Path.WEBSOCKET, atA, packet, now);
        assertTrue(a.forgotten);
    }

    @Test
    void ignoresPacketsThatMakeNoSense() {
        Wire web = new Wire(Path.WEBSOCKET);
        settle(web);
        for (byte[] packet : new byte[][]{{}, {1, 2}, {99, 0, 0, 0, 0, 0, 0, 0, 0}, {1, -1, 0, 0, 0, 0, 0, 0, 0, 5},
                {1, 0, 0, 0, 0, 0, 0, 0, 9, 5}, {2, 0, 0, 0, 0, 0, 0, 0, 9}}) {
            a.stream.received(Path.WEBSOCKET, web.atA, packet, now);
        }
        a.stream.received(Path.UDP, web.atA, new byte[9], now);
        assertEquals(0, a.got.size());
        a.stream.write(new byte[]{1});
        settle(web);
        assertArrayEquals(new byte[]{1}, b.got.toByteArray());
    }
}
