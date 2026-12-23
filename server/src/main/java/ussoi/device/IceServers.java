package ussoi.device;

import ussoi.v1.IceServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.LongSupplier;

/** ICE servers for one peer. TURN credentials follow coturn's use-auth-secret and last 12 hours, so they are sent again before that. */
public final class IceServers {
    public static final int RENEW_H = 6;
    private static final long LIFETIME_S = 12 * 3600;

    private final List<String> stunUrls;
    private final List<String> turnUrls;
    private final String turnSecret;
    private final LongSupplier clockMs;

    public IceServers(List<String> stunUrls, List<String> turnUrls, String turnSecret, LongSupplier clockMs) {
        this.stunUrls = stunUrls;
        this.turnUrls = turnUrls;
        this.turnSecret = turnSecret;
        this.clockMs = clockMs;
    }

    public List<IceServer> forPeer(String name) {
        List<IceServer> servers = new ArrayList<>();
        if (!stunUrls.isEmpty()) servers.add(IceServer.newBuilder().addAllUrls(stunUrls).build());
        if (!turnUrls.isEmpty()) {
            String username = (clockMs.getAsLong() / 1000 + LIFETIME_S) + ":" + name;
            servers.add(IceServer.newBuilder().addAllUrls(turnUrls)
                    .setUsername(username).setCredential(sign(username)).build());
        }
        return servers;
    }

    private String sign(String username) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(turnSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
