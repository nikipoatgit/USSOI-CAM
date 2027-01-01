package ussoi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for a newer server release on GitHub, at the start and then once a day. App releases share the repository and
 * are skipped, and so are prereleases. It only tells about a release and never downloads one. Without an answer, for
 * example without internet or over GitHub's rate limit, nothing is said and the next day tries again.
 */
public final class UpdateChecker implements AutoCloseable {
    /** The releases of this project. */
    static final URI GITHUB = URI.create("https://api.github.com/repos/nikipoatgit/USSOI-CAM/releases?per_page=100");
    private static final int TIMEOUT_MS = 10_000;
    private static final Pattern TAG = Pattern.compile("server-(\\d{1,9})\\.(\\d{1,9})\\.(\\d{1,9})");
    private static final Logger log = LoggerFactory.getLogger(UpdateChecker.class);

    private final URI releases;
    /** A thread of its own, because the request blocks. */
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("updates").daemon().factory());
    private volatile String newer;

    /** @param releases where the list is, {@link #GITHUB} except in tests */
    UpdateChecker(URI releases) {
        this.releases = releases;
    }

    /** Starts checking in the background and returns at once. */
    void start() {
        thread.scheduleWithFixedDelay(this::check, 0, 1, TimeUnit.DAYS);
    }

    /** The newer version as {@code x.y.z}, or {@code null} if none is known. For any thread. */
    public String newer() {
        return newer;
    }

    @Override
    public void close() {
        thread.shutdownNow();
    }

    private void check() {
        try {
            String found = newest(Version.SERVER, fetch());
            if (found != null && !found.equals(newer)) {
                log.info("update available: {} -> {}", Version.SERVER, found);
            }
            newer = found;
        } catch (IOException | RuntimeException e) {
            // Everything is caught: an exception would end the daily checks.
            log.debug("update check failed: {}", e.toString());
        }
    }

    private JsonNode fetch() throws IOException {
        // Not java.net.http: the installers do not contain that module.
        HttpURLConnection connection = (HttpURLConnection) releases.toURL().openConnection();
        connection.setConnectTimeout(TIMEOUT_MS);
        connection.setReadTimeout(TIMEOUT_MS);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
            try (InputStream in = connection.getInputStream()) {
                return new ObjectMapper().readTree(in);
            }
        } finally {
            connection.disconnect();
        }
    }

    /** The highest server version above {@code current} in GitHub's list of releases, or {@code null}. */
    static String newest(String current, JsonNode releases) {
        int[] best = parse("server-" + current);
        String newest = null;
        for (JsonNode release : releases) {
            int[] version = parse(release.path("tag_name").asText());
            if (version == null || release.path("prerelease").asBoolean()) continue;
            if (Arrays.compare(version, best) > 0) {
                best = version;
                newest = version[0] + "." + version[1] + "." + version[2];
            }
        }
        return newest;
    }

    /** The three numbers of a server tag, or {@code null} if it is another one. */
    private static int[] parse(String tag) {
        Matcher m = TAG.matcher(tag);
        if (!m.matches()) return null;
        return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
    }
}
