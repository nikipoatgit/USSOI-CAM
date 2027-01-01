package ussoi.alerts;

import org.junit.jupiter.api.Test;
import ussoi.db.PushStore.Subscription;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.util.Base64;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WebPushTest {
    private static final String BROWSER_KEY = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String AUTH = "BTBZMqHH6r4Tts7J_aSIgg";

    private static byte[] decode(String text) {
        return Base64.getUrlDecoder().decode(text);
    }

    /** The example of RFC 8291, appendix A. */
    @Test
    void encryptsLikeTheStandard() throws Exception {
        AlgorithmParameters curve = AlgorithmParameters.getInstance("EC");
        curve.init(new ECGenParameterSpec("secp256r1"));
        KeyPair own = new KeyPair(
                WebPush.publicKey(decode("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")),
                KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(
                        new BigInteger(1, decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")), curve.getParameterSpec(ECParameterSpec.class))));
        byte[] body = WebPush.encrypt("When I grow up, I want to be a watermelon".getBytes(UTF_8), decode(BROWSER_KEY),
                decode(AUTH), decode("DGv6ra1nlYgDCS1FRnbzlw"), own);
        assertEquals("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8w"
                + "EqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
                Base64.getUrlEncoder().withoutPadding().encodeToString(body));
    }

    @Test
    void callsOnlyKnownPushServices() {
        assertTrue(WebPush.isValid(new Subscription("https://fcm.googleapis.com/fcm/send/x", BROWSER_KEY, AUTH)));
        assertTrue(WebPush.isValid(new Subscription("https://web.push.apple.com/x", BROWSER_KEY, AUTH)));
        for (String endpoint : new String[]{"http://fcm.googleapis.com/x", "https://localhost/x", "https://evilpush.apple.com.test/",
                "https://notpush.apple.com/x", "https://fcm.googleapis.com:8080/x", "https://a@fcm.googleapis.com/x", "nonsense"}) {
            assertFalse(WebPush.isValid(new Subscription(endpoint, BROWSER_KEY, AUTH)), endpoint);
        }
        String offCurve = BROWSER_KEY.substring(0, 80) + "AAAAAAA";
        assertFalse(WebPush.isValid(new Subscription("https://fcm.googleapis.com/x", offCurve, AUTH)));
    }

    @Test
    void theKeyCanBeStored() throws Exception {
        String stored = WebPush.newKey();
        try (WebPush push = new WebPush(stored)) {
            assertEquals(65, decode(push.publicKey()).length);
        }
    }
}
