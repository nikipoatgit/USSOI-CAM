package ussoi.alerts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.db.PushStore.Subscription;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Sends messages to browsers through the push service of their maker, also while no page is open. The message is
 * encrypted for the browser (RFC 8291), so the push service cannot read it, and the server signs each request
 * (RFC 8292). Sending runs on threads of its own.
 */
public final class WebPush implements AutoCloseable {
    /** The push services of the known browsers. Nothing else is called, so that nobody can point the server elsewhere. */
    private static final List<String> SERVICES = List.of("fcm.googleapis.com", "updates.push.services.mozilla.com",
            "push.apple.com", "notify.windows.com");
    /** Who the push service can turn to. It wants an address, and this one tells nothing about the owner. */
    private static final String CONTACT = "https://github.com/nikipoatgit/USSOI-CAM";
    /** How long a push service keeps a message for a browser that is not running. */
    private static final int KEEP_S = 86_400;
    private static final int TOKEN_S = 12 * 3600;
    private static final int TIMEOUT_MS = 10_000;
    private static final int THREADS = 4;
    private static final int MAX_WAITING = 1_000;
    private static final int POINT_BYTES = 65;
    private static final int AUTH_BYTES = 16;
    private static final int RECORD_SIZE = 4096;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL64 = Base64.getUrlEncoder().withoutPadding();
    private static final Logger log = LoggerFactory.getLogger("ussoi.Alerts");

    private final ThreadPoolExecutor threads = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(MAX_WAITING), Thread.ofPlatform().name("push-", 0).daemon().factory(),
            (work, pool) -> log.warn("too many alerts are waiting, one was not sent"));
    private final PrivateKey key;
    private final String publicKey;

    /** @param stored from {@link #newKey}; it must stay the same, because browsers subscribe to it */
    public WebPush(String stored) throws GeneralSecurityException {
        String[] parts = stored.split(" ");
        key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(parts[0])));
        publicKey = parts[1];
        threads.allowCoreThreadTimeOut(true);
    }

    /** Makes the key of a server, as text to store. It is secret. */
    public static String newKey() {
        KeyPair pair = newPair();
        return Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + " "
                + URL64.encodeToString(point((ECPublicKey) pair.getPublic()));
    }

    /** The public key that a browser needs to subscribe, as base64url. */
    public String publicKey() {
        return publicKey;
    }

    /** Whether the values of a browser can be used, and lead to a known push service. */
    public static boolean isValid(Subscription s) {
        try {
            URI uri = URI.create(s.endpoint());
            String host = uri.getHost();
            publicKey(Base64.getUrlDecoder().decode(s.publicKey()));
            return "https".equals(uri.getScheme()) && host != null && uri.getPort() == -1 && uri.getUserInfo() == null
                    && SERVICES.stream().anyMatch(known -> host.equals(known) || host.endsWith("." + known))
                    && Base64.getUrlDecoder().decode(s.auth()).length == AUTH_BYTES;
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return false;
        }
    }

    /**
     * Sends a message. Returns at once. A failure is only logged.
     *
     * @param payload at most about 3,900 bytes
     * @param onGone runs when the browser no longer wants messages
     */
    void send(Subscription to, byte[] payload, Runnable onGone) {
        threads.execute(() -> {
            try {
                int status = post(URI.create(to.endpoint()), encrypt(payload, to));
                if (status == 404 || status == 410) onGone.run();
                else if (status / 100 != 2) log.warn("a push service answered {}", status);
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                log.warn("cannot send an alert: {}", e.getClass().getSimpleName());  // the message may hold the address
            }
        });
    }

    @Override
    public void close() {
        threads.shutdownNow();
    }

    private int post(URI endpoint, byte[] body) throws IOException, GeneralSecurityException {
        // Not java.net.http: the installers do not contain that module.
        HttpURLConnection connection = (HttpURLConnection) endpoint.toURL().openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setRequestProperty("Authorization", "vapid t=" + token(endpoint) + ", k=" + publicKey);
        connection.setRequestProperty("Content-Encoding", "aes128gcm");
        connection.setRequestProperty("Content-Type", "application/octet-stream");
        connection.setRequestProperty("TTL", String.valueOf(KEEP_S));
        connection.setRequestProperty("Urgency", "high");
        try {
            connection.getOutputStream().write(body);
            return connection.getResponseCode();
        } finally {
            connection.disconnect();
        }
    }

    /** Proves to the push service that the message comes from the server that the browser subscribed to. */
    private String token(URI endpoint) throws GeneralSecurityException {
        String head = "{\"typ\":\"JWT\",\"alg\":\"ES256\"}";
        String claims = "{\"aud\":\"https://" + endpoint.getHost() + "\",\"exp\":"
                + (System.currentTimeMillis() / 1000 + TOKEN_S) + ",\"sub\":\"" + CONTACT + "\"}";
        String signed = URL64.encodeToString(utf8(head)) + "." + URL64.encodeToString(utf8(claims));
        Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
        signature.initSign(key);
        signature.update(utf8(signed));
        return signed + "." + URL64.encodeToString(signature.sign());
    }

    private static byte[] encrypt(byte[] payload, Subscription to) throws GeneralSecurityException {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return encrypt(payload, Base64.getUrlDecoder().decode(to.publicKey()), Base64.getUrlDecoder().decode(to.auth()),
                salt, newPair());
    }

    /** The body of RFC 8291, in one record. */
    static byte[] encrypt(byte[] payload, byte[] browserKey, byte[] auth, byte[] salt, KeyPair own)
            throws GeneralSecurityException {
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(own.getPrivate());
        agreement.doPhase(publicKey(browserKey), true);
        byte[] ownKey = point((ECPublicKey) own.getPublic());
        byte[] shared = hmac(hmac(auth, agreement.generateSecret()), utf8("WebPush: info\0"), browserKey, ownKey, new byte[]{1});
        byte[] secret = hmac(salt, shared);
        byte[] cek = Arrays.copyOf(hmac(secret, utf8("Content-Encoding: aes128gcm\0"), new byte[]{1}), 16);
        byte[] nonce = Arrays.copyOf(hmac(secret, utf8("Content-Encoding: nonce\0"), new byte[]{1}), 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] last = Arrays.copyOf(payload, payload.length + 1);
        last[payload.length] = 2;  // marks the last record
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(last);
        return ByteBuffer.allocate(salt.length + 5 + ownKey.length + sealed.length).put(salt).putInt(RECORD_SIZE)
                .put((byte) ownKey.length).put(ownKey).put(sealed).array();
    }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) mac.update(part);
        return mac.doFinal();
    }

    private static KeyPair newPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 does not work", e);
        }
    }

    /** A public key as the 65 bytes that browsers use: 4, x, y. */
    static byte[] point(ECPublicKey key) {
        byte[] result = new byte[POINT_BYTES];
        result[0] = 4;
        put(key.getW().getAffineX(), result, 1);
        put(key.getW().getAffineY(), result, 33);
        return result;
    }

    private static void put(BigInteger number, byte[] to, int at) {
        byte[] bytes = number.toByteArray();
        int skip = Math.max(0, bytes.length - 32);  // a leading zero for the sign
        System.arraycopy(bytes, skip, to, at + 32 - (bytes.length - skip), bytes.length - skip);
    }

    /** Reads the 65 bytes and refuses a point that is not on the curve. */
    static ECPublicKey publicKey(byte[] point) throws GeneralSecurityException {
        if (point.length != POINT_BYTES || point[0] != 4) throw new GeneralSecurityException("not a P-256 key");
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec curve = parameters.getParameterSpec(ECParameterSpec.class);
        BigInteger x = new BigInteger(1, point, 1, 32);
        BigInteger y = new BigInteger(1, point, 33, 32);
        BigInteger p = ((ECFieldFp) curve.getCurve().getField()).getP();
        BigInteger right = x.pow(3).add(curve.getCurve().getA().multiply(x)).add(curve.getCurve().getB()).mod(p);
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0 || !y.pow(2).mod(p).equals(right)) {
            throw new GeneralSecurityException("not on the curve");
        }
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), curve));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
