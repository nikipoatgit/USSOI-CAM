package ussoi;

import org.slf4j.LoggerFactory;

public final class Main {
    public static void main(String[] args) {
        Config config;
        try {
            config = Config.load(args, System.getenv());
        } catch (Config.InvalidConfig e) {
            System.err.println("USSOI cannot start, the configuration is not valid:\n" + e.getMessage());
            System.exit(2);
            return;
        }
        // Must be set before the first logger is created.
        System.setProperty("ussoi.log.level", config.logLevel());

        Server server = new Server(config);
        try {
            server.start();
        } catch (Exception e) {
            LoggerFactory.getLogger(Main.class).debug("startup failure", e);
            System.err.println("USSOI cannot start: " + e.getMessage());
            server.close();
            System.exit(1);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "shutdown"));
    }

    private Main() {}
}
