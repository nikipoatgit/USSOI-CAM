package ussoi.auth;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Allows a number of attempts per client address in a fixed window. */
public final class RateLimiter {
    private static final int MAX_CLIENTS = 10_000;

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
    private final Map<String, Window> windows = new HashMap<>();

    public RateLimiter(int limit, long windowMs, LongSupplier clock) {
        this.limit = limit;
        this.windowMs = windowMs;
        this.clock = clock;
    }

    /** Counts an attempt before it is checked, so parallel attempts cannot pass the limit. */
    public synchronized boolean tryAcquire(String address) {
        long now = clock.getAsLong();
        if (windows.size() >= MAX_CLIENTS) windows.values().removeIf(w -> expired(w, now));
        String key = key(address);
        Window window = windows.get(key);
        if (window == null || expired(window, now)) {
            if (window == null && windows.size() >= MAX_CLIENTS) return false;
            window = new Window(now);
            windows.put(key, window);
        }
        if (window.used >= limit) return false;
        window.used++;
        return true;
    }

    /** Gives an attempt back after a success. */
    public synchronized void release(String address) {
        Window window = windows.get(key(address));
        if (window != null && window.used > 0) window.used--;
    }

    private boolean expired(Window window, long now) {
        return now - window.startedAt >= windowMs;
    }

    /** One IPv6 customer usually has a whole /64, so that counts as one client. */
    private static String key(String address) {
        if (!address.contains(":")) return address;
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            if (bytes.length != 16) return address;
            StringBuilder prefix = new StringBuilder();
            for (int i = 0; i < 8; i++) prefix.append(String.format("%02x", bytes[i]));
            return prefix.toString();
        } catch (UnknownHostException e) {
            return address;
        }
    }
}
