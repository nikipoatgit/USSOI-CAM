package ussoi;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * The versions of this server. The build takes them from proto/version.properties. "Versions" in proto/README.md says
 * what each one means.
 */
public final class Version {
    private static final Properties FILE = read();

    /** Version of this server, for people. Nothing depends on it. */
    public static final String SERVER = FILE.getProperty("release");
    /** The newest version of the messages in proto/ that this server speaks. The website has the same. */
    public static final int PROTOCOL = Integer.parseInt(FILE.getProperty("protocol"));
    /** The oldest one that phones may still speak. */
    public static final int OLDEST_PROTOCOL = Integer.parseInt(FILE.getProperty("oldestProtocol"));

    /**
     * Why an app cannot work with this server, as text for its user.
     *
     * @param protocol the version the app speaks; 0 if it did not say
     * @return {@code null} if they work together
     */
    public static String problemWithApp(int protocol) {
        return problem(protocol, OLDEST_PROTOCOL, PROTOCOL);
    }

    /** The rule behind {@link #problemWithApp}, for a server with these versions. */
    static String problem(int app, int oldest, int newest) {
        if (app < oldest) return "This app is too old for the server. Update the app.";
        if (app > newest) return "This app is newer than the server. Update the server.";
        return null;
    }

    private static Properties read() {
        try (InputStream in = Version.class.getResourceAsStream("/version.properties")) {
            Properties properties = new Properties();
            properties.load(in);
            return properties;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Version() {}
}
