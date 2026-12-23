package ussoi.auth;

import java.util.Base64;

/** What the phone or the browser does for a call with a password. */
public final class TestSealer {
    public static String seal(String publicKey, String purpose, byte[] message) throws Exception {
        return Base64.getEncoder().encodeToString(SealedBox.seal(Base64.getDecoder().decode(publicKey), purpose, message));
    }

    private TestSealer() {}
}
