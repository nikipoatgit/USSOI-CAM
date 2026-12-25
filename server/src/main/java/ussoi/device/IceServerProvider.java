package ussoi.device;

import ussoi.db.SettingsStore.TurnServerConfig;
import ussoi.v1.IceServer;
import ussoi.v1.TurnServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/**
 * The STUN servers, and the TURN servers of the config file and of the admins. {@link DeviceSession} asks it for the
 * servers of each stream. For a TURN server with a shared secret the credentials follow coturn's use-auth-secret and
 * last 12 hours. The secret itself never leaves this class. May be used from any thread.
 */
public final class IceServerProvider {
    /** How the TURN server of the config file is called, in lists and logs. */
    public static final String CONFIG_NAME = "Config file";
    /** Choice of STUN and every TURN server. */
    static final String AUTO = "auto";
    /** Choice of STUN only. */
    static final String NONE = "none";
    /** Id of the TURN server of the config file. The added ones have numbers. */
    private static final String CONFIG = "config";
    /** How long credentials made from a shared secret are valid. */
    private static final long LIFETIME_S = 12 * 3600;

    /**
     * What one stream may use. It holds credentials, so never log the servers.
     *
     * @param name names of the chosen TURN servers, empty for {@link #AUTO} and {@link #NONE}
     * @param servers STUN and TURN servers with their credentials
     */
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
    /** The servers added by admins. Replaced as a whole. */
    private volatile List<TurnServerConfig> added = List.of();

    /**
     * Takes the servers of the config file. Those of the admins come with {@link #setAdded}.
     *
     * @param turnSecret the coturn shared secret of the TURN server in the config file
     * @param clockMs current time in milliseconds since 1970. Tests give their own
     */
    public IceServerProvider(List<String> stunUrls, List<String> turnUrls, String turnSecret, LongSupplier clockMs) {
        this.stunUrls = stunUrls;
        this.turnUrls = turnUrls;
        this.turnSecret = turnSecret;
        this.clockMs = clockMs;
    }

    /** Addresses of the TURN server of the config file, empty if there is none. */
    public List<String> turnUrlsOfConfig() {
        return turnUrls;
    }

    /** Replaces the servers added by admins. Streams that run keep what they have. */
    public void setAdded(List<TurnServerConfig> servers) {
        added = List.copyOf(servers);
    }

    /** What an operator can choose from: ids and names only. STUN is used always, so there is nothing to choose. */
    List<TurnServer> choices() {
        List<TurnServer> choices = new ArrayList<>();
        if (!turnUrls.isEmpty()) choices.add(TurnServer.newBuilder().setId(CONFIG).setName(CONFIG_NAME).build());
        for (TurnServerConfig turn : added) {
            if (!turn.stunOnly()) choices.add(TurnServer.newBuilder().setId(String.valueOf(turn.id())).setName(turn.name()).build());
        }
        return choices;
    }

    /**
     * Checks the form of a choice only, not that the servers exist. It is {@code auto}, {@code none}, or up to 20 ids
     * with commas between them, such as {@code config,3,7}.
     */
    static boolean isChoice(String choice) {
        return choice.matches("auto|none|(?:config|\\d+)(?:,(?:config|\\d+)){0,19}");
    }

    /**
     * Gives the servers for one stream, with new credentials.
     *
     * @param choice a choice that {@link #isChoice} accepts
     * @param peerId the browser that starts the stream. It becomes part of the TURN user name
     * @return empty if one of the chosen TURN servers does not exist, or no longer. Nothing else is used instead
     */
    Optional<Choice> choose(String choice, String peerId) {
        List<IceServer> servers = new ArrayList<>();
        if (!stunUrls.isEmpty()) servers.add(IceServer.newBuilder().addAllUrls(stunUrls).build());
        for (TurnServerConfig turn : added) {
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
        for (TurnServerConfig turn : added) {
            if (turn.stunOnly() || !all && !wanted.remove(String.valueOf(turn.id()))) continue;
            servers.add(credentials(turn, peerId));
            names.add(turn.name());
        }
        if (all) return Optional.of(new Choice("", servers));
        return wanted.isEmpty() ? Optional.of(new Choice(String.join(" + ", names), servers)) : Optional.empty();
    }

    /**
     * The servers for the server's own end of a tunnel, as libdatachannel wants them: the login of a TURN server is part
     * of its address. It speaks plain UDP only, so other addresses are left out. Never log them.
     */
    static List<String> forServer(Choice choice) {
        List<String> urls = new ArrayList<>();
        for (IceServer server : choice.servers()) {
            for (String url : server.getUrlsList()) {
                if (url.startsWith("stun:")) {
                    urls.add(url);
                } else if (url.startsWith("turn:") && !url.contains("transport=tcp")) {
                    urls.add("turn:" + encode(server.getUsername()) + ":" + encode(server.getCredential()) + "@"
                            + url.substring("turn:".length()));
                }
            }
        }
        return urls;
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * Offers a TURN address without a transport over UDP and over TCP, so that WebRTC finds out which one works. By
     * itself WebRTC would try only UDP. An address that names its transport stays as it is.
     */
    private static List<String> withTransports(List<String> urls) {
        return urls.stream().flatMap(url -> url.startsWith("turn:") && !url.contains("?")
                ? Stream.of(url + "?transport=udp", url + "?transport=tcp") : Stream.of(url)).distinct().toList();
    }

    /** A server without a user name has a shared secret as its password. */
    private IceServer credentials(TurnServerConfig turn, String peerId) {
        if (turn.username().isEmpty()) return withSecret(turn.urls(), turn.password(), peerId);
        return IceServer.newBuilder().addAllUrls(withTransports(turn.urls())).setUsername(turn.username()).setCredential(turn.password()).build();
    }

    /**
     * Makes credentials that end by themselves: the user name holds the end time in seconds, the credential signs it.
     */
    private IceServer withSecret(List<String> urls, String secret, String peerId) {
        String username = (clockMs.getAsLong() / 1000 + LIFETIME_S) + ":" + peerId;
        return IceServer.newBuilder().addAllUrls(withTransports(urls)).setUsername(username).setCredential(sign(username, secret)).build();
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
