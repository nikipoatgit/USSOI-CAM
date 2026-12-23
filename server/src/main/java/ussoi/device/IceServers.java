package ussoi.device;

import ussoi.db.SettingsStore.Turn;
import ussoi.v1.IceServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * ICE servers for one peer: those of the config file and those that admins added. For a TURN server with a shared secret
 * the credentials follow coturn's use-auth-secret and last 12 hours, so they are sent again before that.
 */
public final class IceServers {
    public static final int RENEW_H = 6;
    private static final long LIFETIME_S = 12 * 3600;

    private final List<String> stunUrls;
    private final List<String> turnUrls;
    private final String turnSecret;
    private final LongSupplier clockMs;
    private volatile List<Turn> added = List.of();

    public IceServers(List<String> stunUrls, List<String> turnUrls, String turnSecret, LongSupplier clockMs) {
        this.stunUrls = stunUrls;
        this.turnUrls = turnUrls;
        this.turnSecret = turnSecret;
        this.clockMs = clockMs;
    }

    public List<String> turnUrlsOfConfig() {
        return turnUrls;
    }

    /** Peers that are connected get them with the next greeting, see Devices.renewIceServers. */
    public void setAdded(List<Turn> servers) {
        added = List.copyOf(servers);
    }

    public List<IceServer> forPeer(String name) {
        List<IceServer> servers = new ArrayList<>();
        if (!stunUrls.isEmpty()) servers.add(IceServer.newBuilder().addAllUrls(stunUrls).build());
        if (!turnUrls.isEmpty()) servers.add(withSecret(turnUrls, turnSecret, name));
        for (Turn turn : added) {
            servers.add(turn.username().isEmpty() ? withSecret(List.of(turn.url()), turn.password(), name)
                    : IceServer.newBuilder().addUrls(turn.url())
                            .setUsername(turn.username()).setCredential(turn.password()).build());
        }
        return servers;
    }

    private IceServer withSecret(List<String> urls, String secret, String name) {
        String username = (clockMs.getAsLong() / 1000 + LIFETIME_S) + ":" + name;
        return IceServer.newBuilder().addAllUrls(urls).setUsername(username).setCredential(sign(username, secret)).build();
    }

    private static String sign(String username, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
