package ussoi;

import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Settings from server.properties, with USSOI_* environment variables on top. {@link Main} loads them once at the
 * start, and they never change after that. Relative paths start at the folder of {@link InstalledApp#folder}, which is
 * the working directory unless the server was installed.
 *
 * @param httpPort port for plain HTTP, 0 for any free one
 * @param httpBind address both ports listen on, 0.0.0.0 for all
 * @param tlsPort port for HTTPS, 0 for any free one; used only with {@code tlsEnabled}
 * @param tlsCert PEM file, an empty path if not set
 * @param tlsKey PEM file, an empty path if not set
 * @param tlsRedirectHttp sends plain HTTP requests to the TLS port
 * @param webRoot folder of the built web UI; everything in it is public
 * @param dataDir folder of the database
 * @param stunUrls addresses that start with stun: or stuns:, may be empty
 * @param turnUrls addresses that start with turn: or turns:, may be empty
 * @param turnSecret secret shared with the TURN server, empty exactly when {@code turnUrls} is
 * @param lanAnnounce tells phones on the local network about this server with mDNS
 * @param lanName the name phones show for this server
 * @param logLevel TRACE, DEBUG, INFO, WARN or ERROR
 * @param twoStepOff a user whose two-step login is switched off at the start, or empty. For an admin who lost the phone
 */
public record Config(
        int httpPort, String httpBind,
        boolean tlsEnabled, int tlsPort, Path tlsCert, Path tlsKey, boolean tlsRedirectHttp,
        Proxy proxy, Path webRoot, Path dataDir,
        List<String> stunUrls, List<String> turnUrls, String turnSecret,
        boolean lanAnnounce, String lanName,
        String logLevel, String twoStepOff) {

    /** Whose word is taken for a visitor's address: nobody's, cloudflared's, or that of a proxy like nginx or Caddy. */
    public enum Proxy { NONE, CLOUDFLARE, FORWARDED }

    /** Every key the file may have. Another one is an error, so that a typing mistake does not go unnoticed. */
    private static final Set<String> KEYS = Set.of(
            "http.port", "http.bind", "tls.enabled", "tls.port", "tls.cert", "tls.key", "tls.redirectHttp",
            "trustProxy", "web.root", "data.dir", "ice.stun", "ice.turn.urls", "ice.turn.secret",
            "lan.announce", "lan.name", "log.level", "login.twoStepOff");
    private static final Set<String> LOG_LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
    private static final String DEFAULT_STUN = "stun:stun.l.google.com:19302,stun:stun.cloudflare.com:3478";

    /** mDNS allows 63 bytes, and " (2)" is added when two servers have the same name. */
    private static final int MAX_LAN_NAME = 55;

    /** The settings cannot be used. The message lists all problems for the user, one per line. */
    public static final class InvalidConfig extends Exception {
        InvalidConfig(List<String> problems) {
            super(String.join("\n", problems));
        }
    }

    /**
     * Reads and checks the settings. A missing server.properties is fine unless it was named with {@code --config}.
     *
     * @param args arguments of the program; only {@code --config=path} is allowed
     * @param env environment variables of the process
     * @throws InvalidConfig with every problem found, not only the first
     */
    public static Config load(String[] args, Map<String, String> env) throws InvalidConfig {
        Path folder = InstalledApp.folder(env);
        Path file = folder.resolve("server.properties");
        boolean required = false;
        for (String arg : args) {
            if (!arg.startsWith("--config=")) {
                throw new InvalidConfig(List.of("Unknown argument " + arg + ". The only one is --config=path."));
            }
            file = Path.of(arg.substring("--config=".length()));
            required = true;
        }
        Properties properties = new Properties();
        if (required || Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            } catch (IOException | IllegalArgumentException e) {
                throw new InvalidConfig(List.of("Cannot read the config file " + file.toAbsolutePath() + ": " + e));
            }
        }
        Config config = parse(properties, env, folder);
        if (Files.exists(file) && contains(config.webRoot, file)) {
            throw new InvalidConfig(List.of(published("the config file " + file)));
        }
        return config;
    }

    /** Builds the settings from properties that are read already. Tests call it without a file. */
    static Config parse(Properties properties, Map<String, String> env) throws InvalidConfig {
        return parse(properties, env, Path.of(""));
    }

    /** @param folder where relative paths start */
    static Config parse(Properties properties, Map<String, String> env, Path folder) throws InvalidConfig {
        Parser p = new Parser(properties, env, folder);
        for (String key : new TreeSet<>(properties.stringPropertyNames())) {
            if (!KEYS.contains(key)) p.problems.add("Unknown key " + key);
        }
        Config config = new Config(
                p.port("http.port", 8080), p.required("http.bind", "0.0.0.0"),
                p.bool("tls.enabled", false), p.port("tls.port", 8443),
                p.path("tls.cert", p.text("tls.cert", ""), ""), p.path("tls.key", p.text("tls.key", ""), ""),
                p.bool("tls.redirectHttp", false),
                p.proxy("trustProxy"),
                p.requiredPath("web.root", InstalledApp.webFolder()), p.requiredPath("data.dir", "data"),
                p.urls("ice.stun", DEFAULT_STUN, "stun:", "stuns:"), p.urls("ice.turn.urls", "", "turn:", "turns:"),
                p.text("ice.turn.secret", ""),
                p.bool("lan.announce", true), p.required("lan.name", computerName()),
                p.text("log.level", "INFO").toUpperCase(Locale.ROOT),
                p.text("login.twoStepOff", ""));

        config.check(p);
        if (!p.problems.isEmpty()) throw new InvalidConfig(p.problems);
        return config;
    }

    /** The rules that need the finished settings, most of them more than one. */
    private void check(Parser p) {
        if (tlsEnabled) {
            p.readable("tls.cert", tlsCert);
            p.readable("tls.key", tlsKey);
            if (httpPort != 0 && httpPort == tlsPort) {
                p.problems.add("http.port and tls.port must differ");
            }
        } else if (tlsRedirectHttp) {
            p.problems.add("tls.redirectHttp needs tls.enabled=true");
        }
        if (turnUrls.isEmpty() != turnSecret.isEmpty()) {
            p.problems.add("ice.turn.urls and ice.turn.secret must be set together");
        }
        if (contains(webRoot, dataDir)) p.problems.add(published("data.dir"));
        if (tlsEnabled && contains(webRoot, tlsKey)) p.problems.add(published("tls.key"));
        if (lanName.getBytes(StandardCharsets.UTF_8).length > MAX_LAN_NAME) {
            p.problems.add("lan.name is too long, use at most " + MAX_LAN_NAME + " letters");
        }
        if (!LOG_LEVELS.contains(logLevel)) {
            p.problems.add("log.level must be one of TRACE, DEBUG, INFO, WARN, ERROR");
        }
    }

    /** The default for lan.name: the host name without its domain, or USSOI if there is no useful one. */
    private static String computerName() {
        try {
            String name = TextUtils.clean(InetAddress.getLocalHost().getHostName().split("\\.")[0], MAX_LAN_NAME);
            return name.isEmpty() || name.equals("localhost") ? "USSOI" : name;
        } catch (UnknownHostException e) {
            return "USSOI";
        }
    }

    private static String published(String what) {
        return "web.root must not contain " + what + ": everything in web.root can be downloaded without a login";
    }

    /** True if the path is the folder or lies inside it, also through links. */
    private static boolean contains(Path folder, Path path) {
        return real(path).startsWith(real(folder));
    }

    /** Follows links also when the end of the path does not exist yet, like data.dir at the first start. */
    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            Path full = path.toAbsolutePath().normalize();
            return full.getParent() == null ? full : real(full.getParent()).resolve(full.getFileName());
        }
    }

    /** The variable that overrides a key: {@code http.port} becomes {@code USSOI_HTTP_PORT}. */
    static String envName(String key) {
        return "USSOI_" + key.replace('.', '_').toUpperCase(Locale.ROOT);
    }

    /** The generated toString would print the TURN secret. */
    @Override
    public String toString() {
        return "Config[http=" + httpBind + ":" + httpPort + ", tls=" + tlsEnabled + "]";
    }

    /**
     * Reads one value after the other and collects the problems, so that all are reported together. After a problem it
     * returns a usable value and goes on.
     */
    private static final class Parser {
        final List<String> problems = new ArrayList<>();
        private final Properties properties;
        private final Map<String, String> env;
        private final Path folder;

        Parser(Properties properties, Map<String, String> env, Path folder) {
            this.folder = folder;
            this.properties = properties;
            this.env = env;
        }

        /** The variable, else the line of the file, else the fallback. A value that is set but empty counts as set. */
        String text(String key, String fallback) {
            String value = env.get(envName(key));
            if (value == null) value = properties.getProperty(key);
            return value == null ? fallback : value.trim();
        }

        /** Like {@link #text}, but an empty value is a problem. */
        String required(String key, String fallback) {
            String value = text(key, fallback);
            if (!value.isEmpty()) return value;
            problems.add(key + " must not be empty. Remove the line to use the default, " + fallback);
            return fallback;
        }

        Proxy proxy(String key) {
            return switch (text(key, "false").toLowerCase(Locale.ROOT)) {
                case "false" -> Proxy.NONE;
                case "cloudflare" -> Proxy.CLOUDFLARE;
                case "forwarded" -> Proxy.FORWARDED;
                default -> {
                    problems.add(key + " must be false, cloudflare (for cloudflared) or forwarded (for nginx, Caddy"
                            + " and others that set X-Forwarded-For)");
                    yield Proxy.NONE;
                }
            };
        }

        boolean bool(String key, boolean fallback) {
            String value = text(key, String.valueOf(fallback));
            if (value.equalsIgnoreCase("true")) return true;
            if (!value.equalsIgnoreCase("false")) problems.add(key + " must be true or false, not \"" + value + "\"");
            return false;
        }

        /** A port from 0 to 65535. 0 lets the system choose a free one. */
        int port(String key, int fallback) {
            String value = text(key, String.valueOf(fallback));
            try {
                int port = Integer.parseInt(value);
                if (port >= 0 && port <= 65535) return port;
            } catch (NumberFormatException ignored) {
                // reported below
            }
            problems.add(key + " must be a port number, not \"" + value + "\"");
            return fallback;
        }

        /** A list separated by commas. Each entry must start with one of the schemes. May be empty. */
        List<String> urls(String key, String fallback, String... schemes) {
            List<String> urls = Arrays.stream(text(key, fallback).split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            for (String url : urls) {
                if (Arrays.stream(schemes).noneMatch(url::startsWith)) {
                    problems.add(key + ": \"" + url + "\" must start with " + String.join(" or ", schemes));
                }
            }
            return urls;
        }

        Path requiredPath(String key, String fallback) {
            return path(key, required(key, fallback), fallback);
        }

        /**
         * An empty value stays an empty path.
         *
         * @param key only for the error message
         * @param value the path as text
         * @param fallback returned if the value is not a valid path
         */
        Path path(String key, String value, String fallback) {
            try {
                return value.isEmpty() ? Path.of("") : folder.resolve(value);
            } catch (InvalidPathException e) {
                problems.add(key + " is not a valid path: " + e.getReason());
                return Path.of(fallback);
            }
        }

        void readable(String key, Path path) {
            if (path.toString().isEmpty()) problems.add(key + " is required when tls.enabled=true");
            else if (!Files.isReadable(path)) problems.add(key + ": cannot read " + path.toAbsolutePath());
        }
    }
}
