package ussoi.http;

import io.netty.channel.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.RateLimiter;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.Map;

/**
 * How many connections may be open, in total and from one address, so that nobody can use up the memory with them.
 * {@code Server} asks it for each new connection, from any event loop.
 */
public final class ConnectionLimit {
    private static final int TOTAL = 2_000;
    /** Several phones and browsers may share one address. */
    private static final int PER_ADDRESS = 100;
    /** A flood of connections gives one warning a minute, not one each. */
    private static final long LOG_EVERY_NS = 60_000_000_000L;
    private static final Logger log = LoggerFactory.getLogger(ConnectionLimit.class);

    private final int maxTotal;
    private final int maxPerAddress;
    /** Open connections of each client, see {@link RateLimiter#client}. Loopback is not in it. */
    private final Map<String, Integer> open = new HashMap<>();
    private int total;
    private long loggedAt = System.nanoTime() - LOG_EVERY_NS;

    public ConnectionLimit() {
        this(TOTAL, PER_ADDRESS);
    }

    ConnectionLimit(int maxTotal, int maxPerAddress) {
        this.maxTotal = maxTotal;
        this.maxPerAddress = maxPerAddress;
    }

    /** False if this connection must be closed. An accepted one is counted until it closes. */
    public boolean accept(Channel channel) {
        if (!(channel.remoteAddress() instanceof InetSocketAddress remote)) return false;  // already gone
        InetAddress address = remote.getAddress();
        if (!tryOpen(address)) return false;
        channel.closeFuture().addListener(closed -> release(address));
        return true;
    }

    /** Counts a connection, or returns false if there are too many. Loopback counts only for the total. */
    synchronized boolean tryOpen(InetAddress address) {
        // Everybody behind a proxy or tunnel on this computer has the loopback address.
        String client = address.isLoopbackAddress() ? null : RateLimiter.client(address.getHostAddress());
        int fromClient = client == null ? 0 : open.getOrDefault(client, 0);
        if (total >= maxTotal || fromClient >= maxPerAddress) {
            long now = System.nanoTime();
            if (now - loggedAt >= LOG_EVERY_NS) {
                loggedAt = now;
                log.warn("too many connections, refusing {} ({} open, {} from there)", address.getHostAddress(), total, fromClient);
            }
            return false;
        }
        total++;
        if (client != null) open.put(client, fromClient + 1);
        return true;
    }

    /** Must be called once for each {@link #tryOpen} that returned true. */
    synchronized void release(InetAddress address) {
        total--;
        if (!address.isLoopbackAddress()) {
            open.computeIfPresent(RateLimiter.client(address.getHostAddress()), (client, count) -> count == 1 ? null : count - 1);
        }
    }
}
