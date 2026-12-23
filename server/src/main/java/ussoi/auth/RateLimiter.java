package ussoi.auth;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Allows a number of attempts per client address in a fixed window. IPv6 customers often have a whole /48, so all
 * clients of one /48 together get only a few times as many: otherwise each of its 65,536 networks could guess anew.
 */
public final class RateLimiter {
    private static final int MAX_WINDOWS = 10_000;
    private static final int CLIENTS_PER_SITE = 5;
    private static final int CLIENT_BYTES = 8;
    private static final int SITE_BYTES = 6;

    private static final class Window {
        final long startedAt;
        int used;

        Window(long startedAt) {
            this.startedAt = startedAt;
        }
    }

    private final int limit;
    private final long windowMs;
    private final LongSupplier clock;
    /** Oldest first. */
    private final Map<String, Window> windows = new LinkedHashMap<>();

    public RateLimiter(int limit, long windowMs, LongSupplier clock) {
        this.limit = limit;
        this.windowMs = windowMs;
        this.clock = clock;
    }

    /** Counts an attempt before it is checked, so parallel attempts cannot pass the limit. */
    public synchronized boolean tryAcquire(String address) {
        long now = clock.getAsLong();
        dropExpired(now);
        String site = network(address, SITE_BYTES);
        // First the site, so that its refused attempts do not make new windows.
        if (site != null && used(site) >= limit * CLIENTS_PER_SITE) return false;
        String client = client(address);
        if (used(client) >= limit) return false;
        if (site != null) count(site, now);
        count(client, now);
        return true;
    }

    /** Gives an attempt back after a success. */
    public synchronized void release(String address) {
        giveBack(client(address));
        String site = network(address, SITE_BYTES);
        if (site != null) giveBack(site);
    }

    private int used(String key) {
        Window window = windows.get(key);
        return window == null ? 0 : window.used;
    }

    private void count(String key, long now) {
        windows.computeIfAbsent(key, k -> new Window(now)).used++;
        // Forgetting the oldest one is better than refusing everybody new: that would lock out all users.
        if (windows.size() > MAX_WINDOWS) windows.remove(windows.keySet().iterator().next());
    }

    private void giveBack(String key) {
        Window window = windows.get(key);
        if (window != null && window.used > 0) window.used--;
    }

    private void dropExpired(long now) {
        Iterator<Window> oldest = windows.values().iterator();
        while (oldest.hasNext() && now - oldest.next().startedAt >= windowMs) oldest.remove();
    }

    /** What counts as one client: an IPv4 address, or an IPv6 /64, which one customer usually has at least. */
    public static String client(String address) {
        String network = network(address, CLIENT_BYTES);
        return network == null ? address : network;
    }

    /** The first bytes of an IPv6 address with their number, or null for anything else. */
    private static String network(String address, int bytes) {
        if (!address.contains(":")) return null;
        try {
            byte[] all = InetAddress.getByName(address).getAddress();
            return all.length == 16 ? HexFormat.of().formatHex(all, 0, bytes) + "/" + bytes * 8 : null;
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
