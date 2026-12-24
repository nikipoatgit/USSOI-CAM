package ussoi.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * One-time values that make a recorded login useless. Valid once, for 60 seconds. The caller gets one with the server's
 * key and sends it back inside the encrypted request. Safe to use from any thread.
 */
public final class Challenges {
    public static final int BYTES = 24;
    static final long LIFETIME_MS = 60_000;
    /** Above this the oldest one is forgotten, so that nobody can fill the memory. */
    private static final int MAX_OPEN = 10_000;

    private final LongSupplier clock;
    private final Map<String, Long> issued = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_OPEN;
        }
    };

    /** @param clock time in ms */
    public Challenges(LongSupplier clock) {
        this.clock = clock;
    }

    /** Makes a new challenge and remembers it. */
    public synchronized String issue() {
        long now = clock.getAsLong();
        issued.values().removeIf(at -> now - at >= LIFETIME_MS);
        String challenge = Tokens.random(BYTES);
        issued.put(challenge, now);
        return challenge;
    }

    /** Uses up a challenge. False if it is unknown, used or too old. */
    public synchronized boolean redeem(String challenge) {
        Long at = issued.remove(challenge);
        return at != null && clock.getAsLong() - at < LIFETIME_MS;
    }
}
