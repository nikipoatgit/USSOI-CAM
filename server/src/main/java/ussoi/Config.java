package ussoi;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/** Settings from server.properties, with USSOI_* environment variables on top. */
public record Config(
        int httpPort, String httpBind,
        boolean tlsEnabled, int tlsPort, Path tlsCert, Path tlsKey, boolean tlsRedirectHttp,
        boolean trustProxy, Path webRoot, Path dataDir,
        List<String> stunUrls, List<String> turnUrls, String turnSecret,
        String logLevel) {

    private static final Set<String> KEYS = Set.of(
            "http.port", "http.bind", "tls.enabled", "tls.port", "tls.cert", "tls.key", "tls.redirectHttp",
            "trustProxy", "web.root", "data.dir", "ice.stun", "ice.turn.urls", "ice.turn.secret", "log.level");
    private static final Set<String> LOG_LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");
    private static final String DEFAULT_STUN = "stun:stun.l.google.com:19302,stun:stun.cloudflare.com:3478";

    public static final class InvalidConfig extends Exception {
        InvalidConfig(List<String> problems) {
            super(String.join("\n", problems));
        }
    }

    public static Config load(String[] args, Map<String, String> env) throws InvalidConfig {
        Path file = Path.of("server.properties");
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
        return parse(properties, env);
    }

    static Config parse(Properties properties, Map<String, String> env) throws InvalidConfig {
        Parser p = new Parser(properties, env);
        for (String key : new TreeSet<>(properties.stringPropertyNames())) {
            if (!KEYS.contains(key)) p.problems.add("Unknown key " + key);
        }
        boolean tls = p.bool("tls.enabled", false);
        Config config = new Config(
                p.port("http.port", 8080), p.text("http.bind", "0.0.0.0"),
                tls, p.port("tls.port", 8443),
                Path.of(p.text("tls.cert", "")), Path.of(p.text("tls.key", "")),
                p.bool("tls.redirectHttp", false),
                p.bool("trustProxy", false),
                Path.of(p.text("web.root", "../web/dist")), Path.of(p.text("data.dir", "data")),
                p.urls("ice.stun", DEFAULT_STUN, "stun:", "stuns:"), p.urls("ice.turn.urls", "", "turn:", "turns:"),
                p.text("ice.turn.secret", ""),
                p.text("log.level", "INFO").toUpperCase(Locale.ROOT));

        if (tls) {
            p.readable("tls.cert", config.tlsCert);
            p.readable("tls.key", config.tlsKey);
            if (config.httpPort != 0 && config.httpPort == config.tlsPort) {
                p.problems.add("http.port and tls.port must differ");
            }
        } else if (config.tlsRedirectHttp) {
            p.problems.add("tls.redirectHttp needs tls.enabled=true");
        }
        if (config.turnUrls.isEmpty() != config.turnSecret.isEmpty()) {
            p.problems.add("ice.turn.urls and ice.turn.secret must be set together");
        }
        if (!LOG_LEVELS.contains(config.logLevel)) {
            p.problems.add("log.level must be one of TRACE, DEBUG, INFO, WARN, ERROR");
        }
        if (!p.problems.isEmpty()) throw new InvalidConfig(p.problems);
        return config;
    }

    static String envName(String key) {
        return "USSOI_" + key.replace('.', '_').toUpperCase(Locale.ROOT);
    }

    /** The generated toString would print the TURN secret. */
    @Override
    public String toString() {
        return "Config[http=" + httpBind + ":" + httpPort + ", tls=" + tlsEnabled + "]";
    }

    private static final class Parser {
        final List<String> problems = new ArrayList<>();
        private final Properties properties;
        private final Map<String, String> env;

        Parser(Properties properties, Map<String, String> env) {
            this.properties = properties;
            this.env = env;
        }

        String text(String key, String fallback) {
            String value = env.get(envName(key));
            if (value == null) value = properties.getProperty(key);
            return value == null ? fallback : value.trim();
        }

        boolean bool(String key, boolean fallback) {
            String value = text(key, String.valueOf(fallback));
            if (value.equalsIgnoreCase("true")) return true;
            if (!value.equalsIgnoreCase("false")) problems.add(key + " must be true or false, not \"" + value + "\"");
            return false;
        }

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

        void readable(String key, Path path) {
            if (path.toString().isEmpty()) problems.add(key + " is required when tls.enabled=true");
            else if (!Files.isReadable(path)) problems.add(key + ": cannot read " + path.toAbsolutePath());
        }
    }
}
