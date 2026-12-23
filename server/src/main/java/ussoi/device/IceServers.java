package ussoi.device;

import ussoi.db.SettingsStore.Turn;
import ussoi.v1.IceServer;
import ussoi.v1.TurnServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The STUN servers, and the TURN servers of the config file and of the admins. For a TURN server with a shared secret the
 * credentials follow coturn's use-auth-secret and last 12 hours. The secret itself never leaves this class.
 */
public final class IceServers {
    /** How the TURN server of the config file is called, in lists and logs. */
    public static final String CONFIG_NAME = "Config file";
    static final String AUTO = "auto";
    static final String NONE = "none";
    private static final String CONFIG = "config";
    private static final long LIFETIME_S = 12 * 3600;

    /** What one stream may use. name is that of the chosen TURN servers, empty for AUTO and NONE. */
    record Choice(String name, List<IceServer> servers) {
        /** The generated one would print the credentials. */
        @Override
        public String toString() {
            return "Choice[" + name + "]";
        }
    }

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

    public void setAdded(List<Turn> servers) {
        added = List.copyOf(servers);
    }

    /** What an operator can choose from: ids and names only. STUN is used always, so there is nothing to choose. */
    List<TurnServer> choices() {
        List<TurnServer> choices = new ArrayList<>();
        if (!turnUrls.isEmpty()) choices.add(TurnServer.newBuilder().setId(CONFIG).setName(CONFIG_NAME).build());
        for (Turn turn : added) {
            if (!turn.stunOnly()) choices.add(TurnServer.newBuilder().setId(String.valueOf(turn.id())).setName(turn.name()).build());
        }
        return choices;
    }

    static boolean isChoice(String choice) {
        return choice.matches("auto|none|(?:config|\\d+)(?:,(?:config|\\d+)){0,19}");
    }

    /** Empty if one of the chosen TURN servers does not exist, or no longer. Nothing else is used instead. */
    Optional<Choice> choose(String choice, String peerId) {
        List<IceServer> servers = new ArrayList<>();
        if (!stunUrls.isEmpty()) servers.add(IceServer.newBuilder().addAllUrls(stunUrls).build());
        for (Turn turn : added) {
            if (turn.stunOnly()) servers.add(IceServer.newBuilder().addAllUrls(turn.urls()).build());
        }
        if (choice.equals(NONE)) return Optional.of(new Choice("", servers));
        boolean all = choice.equals(AUTO);
        Set<String> wanted = new HashSet<>(List.of(choice.split(",")));
        List<String> names = new ArrayList<>();
        if (!turnUrls.isEmpty() && (all || wanted.remove(CONFIG))) {
            servers.add(withSecret(turnUrls, turnSecret, peerId));
            names.add(CONFIG_NAME);
        }
        for (Turn turn : added) {
            if (turn.stunOnly() || !all && !wanted.remove(String.valueOf(turn.id()))) continue;
            servers.add(credentials(turn, peerId));
            names.add(turn.name());
        }
        if (all) return Optional.of(new Choice("", servers));
        return wanted.isEmpty() ? Optional.of(new Choice(String.join(" + ", names), servers)) : Optional.empty();
    }

    private IceServer credentials(Turn turn, String peerId) {
        if (turn.username().isEmpty()) return withSecret(turn.urls(), turn.password(), peerId);
        return IceServer.newBuilder().addAllUrls(turn.urls()).setUsername(turn.username()).setCredential(turn.password()).build();
    }

    private IceServer withSecret(List<String> urls, String secret, String peerId) {
        String username = (clockMs.getAsLong() / 1000 + LIFETIME_S) + ":" + peerId;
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
