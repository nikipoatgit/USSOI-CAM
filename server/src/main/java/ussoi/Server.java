package ussoi;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.alerts.AlertService;
import ussoi.alerts.WebPush;
import ussoi.api.AdminApi;
import ussoi.api.AlertApi;
import ussoi.api.BrowseApi;
import ussoi.api.DeviceLoginApi;
import ussoi.api.LogsApi;
import ussoi.api.McpApi;
import ussoi.api.PasswordCheck;
import ussoi.api.SealedRequests;
import ussoi.api.SettingsApi;
import ussoi.api.ShellApi;
import ussoi.api.TwoStepApi;
import ussoi.api.UserApi;
import ussoi.auth.Passwords;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.browse.BrowseGrantRegistry;
import ussoi.browse.BrowseSession;
import ussoi.browse.DownloadRegistry;
import ussoi.db.Database;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.McpStore;
import ussoi.db.PushStore;
import ussoi.db.SavedDataCipher;
import ussoi.db.SavedDataStore;
import ussoi.db.SettingsStore;
import ussoi.db.TelemetryLog;
import ussoi.db.TwoStepStore;
import ussoi.db.UserStore;
import ussoi.device.DeviceRegistry;
import ussoi.device.IceServerProvider;
import ussoi.http.ConnectionLimit;
import ussoi.http.HttpHandler;
import ussoi.http.RequestDeadline;
import ussoi.http.Routes;
import ussoi.http.StaticFiles;
import ussoi.http.WebSocketUpgradeHandler;
import ussoi.lan.LanAddresses;
import ussoi.lan.LanAnnouncer;
import ussoi.mcp.McpEndpoint;
import ussoi.mcp.PhoneAccess;
import ussoi.mcp.PhoneSockets;
import ussoi.mcp.PhoneTools;
import ussoi.mcp.Skills;
import ussoi.relay.RelayRegistry;
import ussoi.shell.Shell;
import ussoi.tunnel.ToolPorts;
import ussoi.tunnel.TunnelRegistry;
import ussoi.tunnel.UdpConnector;
import ussoi.tunnel.WebRtcUdpConnector;
import ussoi.ws.CloseCode;
import ussoi.ws.LoginSocketRegistry;
import ussoi.ws.SocketHandler;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Builds the parts, connects them and opens the ports. Every object is made here and passed on by constructor; there
 * are no singletons. {@link Main} creates one, and the tests create their own. It is started once and closed once.
 */
public final class Server implements AutoCloseable {
    /** The largest is an encrypted request, see SealedRequests. */
    private static final int MAX_HTTP_BODY = 20 * 1024;
    /** An HTTP connection without any traffic is closed after this time. */
    private static final int HTTP_IDLE_S = 60;
    private static final int CLOSE_WAIT_S = 4;  // a little longer than SocketHandler waits for its peer
    private static final Logger log = LoggerFactory.getLogger(Server.class);

    private final Config config;
    private final Database db = new Database();
    private final Passwords passwords = new Passwords();
    private final UpdateChecker updates;
    /** Reads the files of the web UI, because reading a file blocks. */
    private final ExecutorService fileReader = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().name("files-", 0).daemon().factory());
    /** Accepts connections. {@link #loops} then does all their work. */
    private final EventLoopGroup acceptor = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    private final EventLoopGroup loops = new MultiThreadIoEventLoopGroup(NioIoHandler.newFactory());
    private final ConnectionLimit limit = new ConnectionLimit();
    /** All open connections and the listening ports, to close them at the end. */
    private final ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    /** Null when nothing is announced. */
    private LanAnnouncer lan;
    /** Null before the start. */
    private UdpConnector udp;
    /** Null before the start. */
    private ToolPorts toolPorts;
    /** Null before the start. */
    private WebPush push;
    private int httpPort;
    private boolean closed;

    /** @param releases where to look for a newer server, see {@link UpdateChecker} */
    Server(Config config, URI releases) {
        this.config = config;
        this.updates = new UpdateChecker(releases);
    }

    /**
     * Opens the database, builds all parts and listens. Blocks until the ports are open. The first start creates an
     * admin.
     *
     * @throws Exception with a message for the user, for example if a port is in use; call {@link #close} then
     */
    public void start() throws Exception {
        log.info("USSOI ground station {} starting", Version.SERVER);
        SslContext tls = config.tlsEnabled() ? loadCertificate() : null;
        db.open(config.dataDir());
        UserStore users = new UserStore(db);
        SavedDataCipher cipher = SavedDataCipher.open(config.dataDir());
        TwoStepStore twoStep = new TwoStepStore(db, cipher);
        DeviceStore store = new DeviceStore(db);
        SettingsStore settings = new SettingsStore(db, db.currentWorkspace().join());
        settings.load();
        EventLog events = new EventLog(db, settings);
        TelemetryLog telemetry = new TelemetryLog(db, settings);
        createFirstAdmin(users);
        if (!config.twoStepOff().isEmpty() && twoStep.disable(config.twoStepOff()).join()) {
            log.warn("two-step login of {} is off, as login.twoStepOff says. Remove that line now", config.twoStepOff());
        }
        PushStore subscriptions = new PushStore(db);
        push = new WebPush(settings.pushKey(WebPush::newKey).join());
        AlertService alerts = new AlertService(events, subscriptions, push);

        udp = new WebRtcUdpConnector();
        TunnelRegistry tunnels = new TunnelRegistry(loops, store, udp);
        toolPorts = new ToolPorts(acceptor, loops, bindAddress(0).getAddress(), limit::accept, connections, store, tunnels);
        LoginSocketRegistry logins = new LoginSocketRegistry();
        RelayRegistry<Shell> shells = new RelayRegistry<>(loops, "Another shell was opened on this phone.",
                (owner, loop, onEnd) -> new Shell(owner, loop, events, onEnd));
        BrowseGrantRegistry grants = new BrowseGrantRegistry(events);
        SavedDataStore saved = new SavedDataStore(db, cipher);
        int encrypted = saved.encryptOld().join();
        if (encrypted > 0) log.info("encrypted {} saved entries of phones", encrypted);
        RelayRegistry<BrowseSession> browseSessions = new RelayRegistry<>(loops,
                "The data of this phone was opened on another page.",
                (owner, loop, onEnd) -> new BrowseSession(owner, loop, grants, saved, onEnd));
        DownloadRegistry downloads = new DownloadRegistry(loops, logins);
        IceServerProvider ice = new IceServerProvider(config.stunUrls(), config.turnUrls(), config.turnSecret(),
                System::currentTimeMillis);
        ice.setAdded(settings.turnServers().join());
        DeviceRegistry devices = new DeviceRegistry(loops, store, tunnels, shells, browseSessions, downloads, ice,
                events, telemetry, alerts);
        Routes routes = new Routes(users);
        SealedRequests sealed = new SealedRequests(passwords);
        sealed.register(routes);
        new UserApi(users, store, devices, tunnels, toolPorts, logins, passwords, events, sealed, twoStep)
                .register(routes);
        new AdminApi(users, store, devices, tunnels, logins, passwords, events, sealed, updates, twoStep)
                .register(routes);
        new DeviceLoginApi(store, passwords, events, sealed).register(routes);
        new SettingsApi(settings, ice, devices, events, telemetry, sealed).register(routes);
        PasswordCheck check = new PasswordCheck(users, store, passwords, events);
        new ShellApi(check, devices, shells, sealed).register(routes);
        new BrowseApi(check, devices, grants, saved, browseSessions, downloads, events, sealed).register(routes);
        new LogsApi(telemetry, events).register(routes);
        new TwoStepApi(twoStep, check, logins, events, sealed).register(routes);
        new AlertApi(events, store, subscriptions, push).register(routes);
        McpStore links = new McpStore(db, cipher);
        new McpApi(links, events).register(routes);
        PhoneSockets agentSockets = new PhoneSockets();
        PhoneAccess access = new PhoneAccess(agentSockets, browseSessions, shells, events);
        McpEndpoint mcp = new McpEndpoint(links, new PhoneTools(store, devices, events, telemetry, access, new Skills()), events);

        scheduleUpkeep(events, telemetry, logins);
        if (!Files.isRegularFile(config.webRoot().resolve("index.html"))) {
            log.warn("no web UI in {}. Run \"npm run build\" in web/ or set web.root.", config.webRoot().toAbsolutePath());
        }
        WebSocketUpgradeHandler sockets = new WebSocketUpgradeHandler(users, store, devices, tunnels, shells,
                browseSessions, downloads, logins, agentSockets);
        StaticFiles site = new StaticFiles(config.webRoot(), fileReader);
        int tlsPort = 0;
        if (tls != null) {
            tlsPort = listen("https", config.tlsPort(), tls,
                    new HttpHandler.Shared(routes, sockets, downloads, site, mcp, config.proxy(), 0));
        }
        httpPort = listen("http", config.httpPort(), null, new HttpHandler.Shared(routes, sockets, downloads, site, mcp,
                config.proxy(), config.tlsRedirectHttp() ? tlsPort : 0));
        toolPorts.openSaved();
        if (!config.tlsRedirectHttp()) openToLan();
        updates.start();
    }

    /** Deletes old logs every hour and closes the sockets of expired logins every minute. */
    private void scheduleUpkeep(EventLog events, TelemetryLog telemetry, LoginSocketRegistry logins) {
        loops.scheduleWithFixedDelay(events::prune, 0, 1, TimeUnit.HOURS);
        loops.scheduleWithFixedDelay(telemetry::prune, 0, 1, TimeUnit.HOURS);
        loops.scheduleWithFixedDelay(logins::closeExpired, 1, 1, TimeUnit.MINUTES);
    }

    /** Phones do not trust a self-signed certificate, so only plain HTTP is offered on the LAN. */
    private void openToLan() throws IOException {
        InetAddress bind = new InetSocketAddress(config.httpBind(), httpPort).getAddress();
        if (bind.isLoopbackAddress()) return;
        String urls = LanAddresses.find(bind).stream().map(a -> "http://" + a.getHostAddress() + ":" + httpPort)
                .collect(Collectors.joining("  "));
        if (!urls.isEmpty()) log.info("on this network: {}", urls);
        if (config.lanAnnounce()) {
            lan = new LanAnnouncer(bind, config.lanName(), httpPort);
            lan.start();
        }
    }

    /** The real port, also when the configuration says 0. */
    public int httpPort() {
        return httpPort;
    }

    /** Stops in an order that lets the sessions save their state before the database closes. */
    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        log.info("stopping");
        updates.close();
        if (lan != null) lan.stop();
        if (toolPorts != null) toolPorts.close();
        for (Channel channel : connections) {
            if (channel.pipeline().get(HttpServerCodec.class) == null && channel.parent() != null) {
                SocketHandler.close(channel, CloseCode.GOING_AWAY, "server is stopping");
            } else {
                channel.close();
            }
        }
        connections.newCloseFuture().awaitUninterruptibly(CLOSE_WAIT_S, TimeUnit.SECONDS);
        acceptor.shutdownGracefully(0, 2, TimeUnit.SECONDS).awaitUninterruptibly();
        loops.shutdownGracefully(0, 5, TimeUnit.SECONDS).awaitUninterruptibly();
        if (udp != null) udp.close();
        if (push != null) push.close();
        fileReader.shutdown();
        passwords.close();
        db.close();
        if (lan != null) lan.awaitStopped(3, TimeUnit.SECONDS);
    }

    /**
     * Opens one port.
     *
     * @param port 0 for any free one
     * @param tls null for plain HTTP
     * @return the real port
     * @throws IOException with a message for the user
     */
    private int listen(String scheme, int port, SslContext tls, HttpHandler.Shared shared) throws IOException {
        InetSocketAddress address = bindAddress(port);
        ServerBootstrap bootstrap = new ServerBootstrap()
                .group(acceptor, loops)
                .channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childHandler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        if (!limit.accept(channel)) {
                            channel.close();
                            return;
                        }
                        connections.add(channel);
                        ChannelPipeline p = channel.pipeline();
                        p.addLast(HttpHandler.IDLE, new IdleStateHandler(true, 0, 0, HTTP_IDLE_S / 2, TimeUnit.SECONDS));
                        if (tls != null) p.addLast(tls.newHandler(channel.alloc()));
                        p.addLast(new RequestDeadline(RequestDeadline.LIMIT_MS));
                        p.addLast(new HttpServerCodec(), new HttpObjectAggregator(MAX_HTTP_BODY), new HttpHandler(shared));
                    }
                });
        var bound = bootstrap.bind(address).awaitUninterruptibly();
        if (!bound.isSuccess()) {
            throw new IOException("cannot listen on " + config.httpBind() + ":" + port + " (" + bound.cause().getMessage()
                    + "). Is the port in use, or below 1024 without the right to use it?");
        }
        connections.add(bound.channel());
        int actual = ((InetSocketAddress) bound.channel().localAddress()).getPort();
        log.info("listening on {}://{}:{}", scheme, config.httpBind(), actual);
        return actual;
    }

    private InetSocketAddress bindAddress(int port) throws IOException {
        InetSocketAddress address = new InetSocketAddress(config.httpBind(), port);
        if (address.isUnresolved()) throw new IOException("http.bind is not a known address: " + config.httpBind());
        return address;
    }

    private SslContext loadCertificate() throws IOException {
        try {
            return SslContextBuilder.forServer(config.tlsCert().toFile(), config.tlsKey().toFile()).build();
        } catch (IllegalArgumentException | IOException e) {
            throw new IOException("tls.cert or tls.key is not a valid PEM file: " + e.getMessage(), e);
        }
    }

    /** Creates the user "admin" with a random password if there is no user yet. */
    private void createFirstAdmin(UserStore users) throws IOException {
        if (!users.isEmpty().join()) return;
        String password = Tokens.random(12);
        String hash = passwords.hash(password).join();
        Path file = InstalledApp.firstPasswordFile(System.getenv());
        // Before the user is added: if this fails, the next start tries again with a new password.
        if (file != null) savePrivately(file, "User: admin\nPassword: " + password + "\n");
        users.add(new UserStore.User("admin", "Administrator", Role.ADMIN, System.currentTimeMillis(), hash),
                UserStore.Rooms.ALL).join();
        if (file != null) {
            System.out.println("First start. The password of the user \"admin\" is in " + file
                    + ". Change it on the admin page and delete the file.");
            return;
        }
        // Printed, not logged, so it does not end up in a log file.
        System.out.println("\n  First start. Log in with user \"admin\" and password \"" + password
                + "\"\n  It is shown only once. Change it on the admin page.\n");
    }

    /** Writes a new file that only this user can read. For Linux and macOS. */
    private static void savePrivately(Path file, String text) throws IOException {
        Files.deleteIfExists(file);
        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, text);
    }
}
