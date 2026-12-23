package ussoi.auth;

import org.junit.jupiter.api.Test;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Properties;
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
    void opensTheMessageThatAllSidesTest() throws Exception {
        Properties shared = new Properties();
        try (Reader file = Files.newBufferedReader(Path.of("../proto/sealed-box-test.properties"))) {
            shared.load(file);
        }
        SealedBox box = new SealedBox(Base64.getDecoder().decode(shared.getProperty("seed")));
        String purpose = shared.getProperty("purpose");
        String sealed = shared.getProperty("sealed");
        assertEquals(shared.getProperty("publicKey"), box.publicKey());
        assertEquals(shared.getProperty("message"), new String(box.open(purpose, sealed), StandardCharsets.UTF_8));

        assertThrows(GeneralSecurityException.class, () -> box.open("/api/other", sealed));
        assertThrows(GeneralSecurityException.class, () -> new SealedBox().open(purpose, sealed));
        byte[] changed = Base64.getDecoder().decode(sealed);
        for (int at : new int[]{0, 1100, changed.length - 1}) {
            changed[at] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> box.open(purpose, Base64.getEncoder().encodeToString(changed)));
            changed[at] ^= 1;
        }
        for (String broken : new String[]{"", "AAAA", "not base64"}) {
            assertThrows(GeneralSecurityException.class, () -> box.open(purpose, broken));
        }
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
