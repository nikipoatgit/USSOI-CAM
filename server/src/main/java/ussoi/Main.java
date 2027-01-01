package ussoi;

import org.slf4j.LoggerFactory;

/** Starts the ground station: loads the {@link Config}, runs the {@link Server} and stops it when the process ends. */
public final class Main {
    /**
     * Exits with 2 if the settings are not valid, and with 1 if the server cannot start. Otherwise it returns, and the
     * threads of the server keep the process alive.
     */
    public static void main(String[] args) {
        if (InstalledApp.reopenedInTerminal(System.getenv())) return;
        Config config;
        try {
            config = Config.load(args, System.getenv());
        } catch (Config.InvalidConfig e) {
            System.err.println("USSOI cannot start, the configuration is not valid:\n" + e.getMessage());
            InstalledApp.waitBeforeClosing();
            System.exit(2);
            return;
        }
        // Must be set before the first logger is created.
        System.setProperty("ussoi.log.level", config.logLevel());

        if (InstalledApp.isInstalled()) {
            System.out.println("The data is in " + config.dataDir().toAbsolutePath());
        }
        Server server = new Server(config, UpdateChecker.GITHUB);
        try {
            server.start();
        } catch (Exception e) {
            LoggerFactory.getLogger(Main.class).debug("startup failure", e);
            System.err.println("USSOI cannot start: " + e.getMessage());
            server.close();
            InstalledApp.waitBeforeClosing();
            System.exit(1);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "shutdown"));
    }

    private Main() {}
}
