package ussoi.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** One-time values that make a recorded phone login useless. Valid once, for 60 seconds. */
public final class Challenges {
    public static final int BYTES = 24;
    static final long LIFETIME_MS = 60_000;
    private static final int MAX_OPEN = 10_000;

    private final LongSupplier clock;
    private final Map<String, Long> issued = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_OPEN;
        }
    };

    public Challenges(LongSupplier clock) {
        this.clock = clock;
    }

    public synchronized String issue() {
        long now = clock.getAsLong();
        issued.values().removeIf(at -> now - at >= LIFETIME_MS);
        String challenge = Tokens.random(BYTES);
        issued.put(challenge, now);
        return challenge;
    }

    public synchronized boolean redeem(String challenge) {
        Long at = issued.remove(challenge);
        return at != null && clock.getAsLong() - at < LIFETIME_MS;
    }
}
