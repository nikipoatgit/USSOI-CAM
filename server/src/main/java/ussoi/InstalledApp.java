package ussoi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * What differs when the server runs from an installer (.deb, .exe or .dmg) and not from this repository: the web UI
 * comes with it, and settings and data are in a folder of the user, because the program's own folder is read only and
 * replaced by an update.
 */
final class InstalledApp {
    /** Set by the launcher, see the installer task in build.gradle. */
    private static final String WEB_FOLDER = System.getProperty("ussoi.web");

    static boolean isInstalled() {
        return WEB_FOLDER != null;
    }

    /** The default of web.root. */
    static String webFolder() {
        return isInstalled() ? WEB_FOLDER : "../web/dist";
    }

    /** Where server.properties and relative paths start: the working directory, unless the server is installed. */
    static Path folder(Map<String, String> env) {
        return isInstalled() ? userFolder(System.getProperty("os.name"), System.getProperty("user.home"), env) : Path.of("");
    }

    /** The usual folder for data of a program on each system. It may not exist yet. */
    static Path userFolder(String os, String home, Map<String, String> env) {
        if (os.startsWith("Windows")) {
            String local = env.get("LOCALAPPDATA");
            return (local == null ? Path.of(home, "AppData", "Local") : Path.of(local)).resolve("USSOI");
        }
        if (os.startsWith("Mac")) return Path.of(home, "Library", "Application Support", "USSOI");
        String service = env.get("STATE_DIRECTORY");  // set by systemd, see packaging/linux/ussoi.service
        if (service != null) return Path.of(service);
        String data = env.get("XDG_DATA_HOME");
        return (data == null || data.isEmpty() ? Path.of(home, ".local", "share") : Path.of(data)).resolve("ussoi");
    }

    /**
     * The file for the first password when the server runs as a service, where all printed text ends in the system log.
     * Null when somebody can read it on the screen.
     */
    static Path firstPasswordFile(Map<String, String> env) {
        return isInstalled() && env.containsKey("STATE_DIRECTORY") ? folder(env).resolve("first-password.txt") : null;
    }

    /**
     * macOS starts an app without a window for its text, so nobody would see the first password. This starts the app
     * again inside Terminal.
     *
     * @return true if that worked and this process must end
     */
    static boolean reopenedInTerminal(Map<String, String> env) {
        String launcher = System.getProperty("jpackage.app-path");
        if (!isInstalled() || launcher == null || !System.getProperty("os.name").startsWith("Mac")
                || env.containsKey("TERM")) return false;
        try {
            return new ProcessBuilder("open", "-a", "Terminal", launcher).start().waitFor() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Keeps the window open after an error, which would close before anybody can read it. */
    static void waitBeforeClosing() {
        if (!isInstalled() || System.console() == null) return;
        System.console().readLine("%nPress Enter to close.");
    }

    private InstalledApp() {}
}
