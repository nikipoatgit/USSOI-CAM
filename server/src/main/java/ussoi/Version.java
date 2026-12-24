package ussoi;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;

/** The versions this server reports to phones, browsers and people. */
public final class Version {
    /** Version of the messages in proto/. A phone or browser with another one is refused. */
    public static final int PROTOCOL = 3;
    /** Version of this server, written into version.properties by the build from build.gradle. */
    public static final String SERVER = read();

    private static String read() {
        try (InputStream in = Version.class.getResourceAsStream("/version.properties")) {
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Version() {}
}
