package ussoi.auth;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AuthTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    @Test
    void passwordsAreSaltedAndVerified() {
        String stored = Passwords.hashNow("correct horse");
        assertNotEquals(stored, Passwords.hashNow("correct horse"));
        assertTrue(Passwords.verifyNow("correct horse", stored));
        assertFalse(Passwords.verifyNow("wrong", stored));
        try (Passwords passwords = new Passwords()) {
            assertFalse(passwords.verify("anything", null).join());
        }
    }

    @Test
    void challengesWorkOnceAndExpire() {
        Challenges challenges = new Challenges(now::get);
        String used = challenges.issue();
        assertTrue(challenges.redeem(used));
        assertFalse(challenges.redeem(used));
        String late = challenges.issue();
        now.addAndGet(Challenges.LIFETIME_MS);
        assertFalse(challenges.redeem(late));
        assertFalse(challenges.redeem("made up"));
    }

    @Test
    void rateLimitCountsPerClientAndRecovers() {
        RateLimiter limiter = new RateLimiter(2, 1000, now::get);
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertFalse(limiter.tryAcquire("1.1.1.1"));
        assertTrue(limiter.tryAcquire("2.2.2.2"));
        limiter.release("1.1.1.1");
        assertTrue(limiter.tryAcquire("1.1.1.1"));
        assertFalse(limiter.tryAcquire("1.1.1.1"));
        now.addAndGet(1000);
        assertTrue(limiter.tryAcquire("1.1.1.1"));
    }

    @Test
    void oneIpv6NetworkIsOneClient() {
        RateLimiter limiter = new RateLimiter(1, 1000, now::get);
        assertTrue(limiter.tryAcquire("2001:db8:1:2::1"));
        assertFalse(limiter.tryAcquire("2001:db8:1:2:ffff::9"));
        assertTrue(limiter.tryAcquire("2001:db8:1:3::1"));
    }
}
