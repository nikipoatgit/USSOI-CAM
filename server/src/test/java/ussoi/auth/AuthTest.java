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
    void iceServersOpenOnlyForTheirReceiver() throws Exception {
        Properties shared = new Properties();
        try (Reader file = Files.newBufferedReader(Path.of("../proto/sealed-ice-test.properties"))) {
            shared.load(file);
        }
        SealedBox receiver = new SealedBox(Base64.getDecoder().decode(shared.getProperty("seed")));
        byte[] message = Base64.getDecoder().decode(shared.getProperty("message"));
        String browser = shared.getProperty("browserPurpose");
        String phone = shared.getProperty("phonePurpose");
        assertEquals(shared.getProperty("publicKey"), receiver.publicKey());
        assertArrayEquals(message, receiver.open(browser, shared.getProperty("browserSealed")));
        assertArrayEquals(message, receiver.open(phone, shared.getProperty("phoneSealed")));
        assertThrows(GeneralSecurityException.class, () -> receiver.open(phone, shared.getProperty("browserSealed")));
        assertThrows(GeneralSecurityException.class, () -> receiver.open(browser, shared.getProperty("phoneSealed")));
    }

    @Test
    void framesAreTheSameOnAllSidesAndOpenOnlyInOrder() throws Exception {
        Properties shared = new Properties();
        try (Reader file = Files.newBufferedReader(Path.of("../proto/browse-frames-test.properties"))) {
            shared.load(file);
        }
        byte[] key = Base64.getDecoder().decode(shared.getProperty("key"));
        byte[] first = Base64.getDecoder().decode(shared.getProperty("toServerFrame0"));
        byte[] second = Base64.getDecoder().decode(shared.getProperty("toServerFrame1"));
        FrameCipher server = new FrameCipher(key);
        assertEquals(shared.getProperty("toServerText0"), new String(server.open(first)));
        assertEquals(shared.getProperty("toServerText1"), new String(server.open(second)));
        assertEquals(shared.getProperty("fromServerFrame0"),
                Base64.getEncoder().encodeToString(server.seal(shared.getProperty("fromServerText0").getBytes())));
        assertEquals(shared.getProperty("savedText"),
                new String(new TestFrames(key).openSaved(Base64.getDecoder().decode(shared.getProperty("savedBox")))));
        assertEquals("x", new String(new TestFrames(key).openSaved(FrameCipher.sealSaved(key, "x".getBytes()))));

        assertThrows(GeneralSecurityException.class, () -> server.open(second), "repeated");
        assertThrows(GeneralSecurityException.class, () -> new FrameCipher(key).open(second), "one left out");
        assertThrows(GeneralSecurityException.class, () -> new FrameCipher(key).open(new FrameCipher(key).seal(first)), "sent back");
        assertThrows(GeneralSecurityException.class, () -> new FrameCipher(FrameCipher.newKey()).open(first));
        first[3] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> new FrameCipher(key).open(first), "changed");
    }

    @Test
    void sealsForAnyUsableKey() throws Exception {
        SealedBox receiver = new SealedBox();
        byte[] key = Base64.getDecoder().decode(receiver.publicKey());
        byte[] box = SealedBox.seal(key, "a", new byte[0]);
        assertEquals(1136, box.length);
        assertEquals(0, receiver.open("a", Base64.getEncoder().encodeToString(box)).length);
        assertFalse(java.util.Arrays.equals(box, SealedBox.seal(key, "a", new byte[0])), "every box has its own key");
        for (byte[] bad : new byte[][]{{}, new byte[10], new byte[1216], new byte[1217]}) {
            assertThrows(GeneralSecurityException.class, () -> SealedBox.seal(bad, "a", new byte[1]));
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

    @Test
    void oneIpv6SiteCannotGuessWithAllItsNetworks() {
        RateLimiter limiter = new RateLimiter(2, 1000, now::get);
        int allowed = 0;
        for (int i = 0; i < 50; i++) if (limiter.tryAcquire("2001:db8:1:" + Integer.toHexString(i) + "::1")) allowed++;
        assertEquals(10, allowed);
        assertTrue(limiter.tryAcquire("2001:db8:2:1::1"), "another site is not affected");
        limiter.release("2001:db8:1:0::1");
        assertTrue(limiter.tryAcquire("2001:db8:1:99::1"), "a success gives the attempt back to the site too");
        now.addAndGet(1000);
        assertTrue(limiter.tryAcquire("2001:db8:1:0::1"));
    }

    @Test
    void manyAddressesDoNotLockOthersOut() {
        RateLimiter limiter = new RateLimiter(1, 1000, now::get);
        for (int i = 0; i < 12_000; i++) assertTrue(limiter.tryAcquire("10." + (i >> 16) + "." + (i >> 8 & 255) + "." + (i & 255)));
        assertTrue(limiter.tryAcquire("192.0.2.1"));
        assertFalse(limiter.tryAcquire("192.0.2.1"));
    }
}
