package ussoi.tunnel;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.concurrent.GlobalEventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.db.DeviceStore;
import ussoi.db.DeviceStore.TunnelPort;
import ussoi.db.DeviceStore.TunnelRow;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Predicate;

/**
 * The plain TCP and UDP ports of the tunnels, for programs that cannot use a WebSocket. A tunnel has one number for
 * both. All ports are closed until an admin opens them, because nothing on them checks who connects.
 *
 * <p>Methods may be called from any thread. Ports are opened and closed one after the other on the thread
 * {@code ports}, because that blocks.
 */
public final class ToolPorts implements AutoCloseable {
    /** From where a port can be reached. */
    public enum OpenTo {
        /** The port is closed. */
        OFF,
        /** Only programs on the computer of the server. */
        SERVER,
        /** Everybody who can reach the address that {@code http.bind} names. */
        NETWORK;

        /** The word for the API and the database. */
        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Empty if there is no such word. */
        public static Optional<OpenTo> parse(String word) {
            for (OpenTo value : values()) if (value.word().equals(word)) return Optional.of(value);
            return Optional.empty();
        }
    }

    /**
     * The port of a tunnel as it is now.
     *
     * @param number 0 if the tunnel never had one
     * @param error why the port is not open although it should be, or {@code null}
     */
    public record State(OpenTo openTo, int number, String error) {}

    /** A port cannot be opened. The message is for the user. */
    public static final class PortException extends RuntimeException {
        PortException(String message) {
            super(message);
        }
    }

    private record Key(String deviceId, String tunnelId) {
        static Key of(TunnelRow row) {
            return new Key(row.deviceId(), row.tunnelId());
        }
    }

    /** The two sockets of a port and the TCP connections to it. */
    private record Sockets(Channel tcp, Channel udp, ChannelGroup connections) {}

    private static final int FIRST_PORT = 5760;
    private static final int LAST_PORT = FIRST_PORT + 999;
    /** Longer datagrams do not exist. */
    private static final int MAX_DATAGRAM = 65_535;
    private static final State NONE = new State(OpenTo.OFF, 0, null);
    private static final Logger log = LoggerFactory.getLogger(ToolPorts.class);

    private final ExecutorService thread = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("ports").daemon().factory());
    private final EventLoopGroup acceptor;
    private final EventLoopGroup loops;
    private final InetAddress network;
    private final Predicate<Channel> limit;
    private final ChannelGroup all;
    private final DeviceStore store;
    private final TunnelRegistry tunnels;
    private final Map<Key, State> states = new ConcurrentHashMap<>();
    /** Used on the thread {@code ports} only. */
    private final Map<Key, Sockets> open = new ConcurrentHashMap<>();

    /**
     * @param network the address for {@link OpenTo#NETWORK}. If it is a loopback address, that choice is refused
     * @param limit counts a new TCP connection, or says false if it must be closed
     * @param all gets every socket, so that the owner can close them at the end
     */
    public ToolPorts(EventLoopGroup acceptor, EventLoopGroup loops, InetAddress network, Predicate<Channel> limit,
                     ChannelGroup all, DeviceStore store, TunnelRegistry tunnels) {
        this.acceptor = acceptor;
        this.loops = loops;
        this.network = network;
        this.limit = limit;
        this.all = all;
        this.store = store;
        this.tunnels = tunnels;
        tunnels.onDeviceRemoved(this::removeDevice);
    }

    /** The port of a tunnel at this moment. */
    public State state(TunnelRow row) {
        return states.getOrDefault(Key.of(row), NONE);
    }

    /**
     * Opens the ports that were open before the server stopped. Waits until that is done. One that cannot be opened is
     * logged and shown in its {@link #state}.
     */
    public void openSaved() {
        CompletableFuture.runAsync(() -> {
            for (TunnelPort saved : store.tunnelPorts().join()) {
                Key key = Key.of(saved.tunnel());
                OpenTo openTo = OpenTo.parse(saved.openTo()).orElse(OpenTo.OFF);
                String error = null;
                if (openTo != OpenTo.OFF) {
                    try {
                        open.put(key, bind(saved.tunnel(), openTo, saved.number()));
                    } catch (IOException | PortException e) {
                        error = "Port " + saved.number() + " cannot be opened: " + e.getMessage();
                        log.warn("{}/{}: {}", key.deviceId, key.tunnelId, error);
                    }
                }
                states.put(key, new State(openTo, saved.number(), error));
            }
        }, thread).join();
    }

    /**
     * Opens or closes the port of a tunnel and stores the choice. Programs that are connected to it are disconnected.
     * The number stays the same if it is free, otherwise the tunnel gets another one.
     *
     * @return the new state, or a failure with a {@link PortException}
     */
    public CompletableFuture<State> set(TunnelRow row, OpenTo openTo) {
        try {
            return CompletableFuture.supplyAsync(() -> change(row, openTo), thread);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private State change(TunnelRow row, OpenTo openTo) {
        Key key = Key.of(row);
        State old = state(row);
        if (openTo == OpenTo.NETWORK) requireNetwork();
        close(key);
        try {
            int number = old.number;
            if (openTo != OpenTo.OFF) {
                Sockets sockets = bindFree(row, openTo, old.number);
                open.put(key, sockets);
                number = ((InetSocketAddress) sockets.tcp.localAddress()).getPort();
            }
            if (number != 0 && !store.savePort(new TunnelPort(row, number, openTo.word())).join()) {
                throw new PortException("This tunnel was removed.");
            }
            State next = new State(openTo, number, null);
            states.put(key, next);
            return next;
        } catch (RuntimeException e) {
            close(key);  // what is not stored must not stay open
            states.put(key, new State(OpenTo.OFF, old.number, null));
            throw e;
        }
    }

    private void requireNetwork() {
        if (network.isLoopbackAddress()) {
            throw new PortException("The server is only open to its own computer. Change http.bind in its settings file first.");
        }
    }

    /** Opens the wanted number, or else the first free one that belongs to no other tunnel. */
    private Sockets bindFree(TunnelRow row, OpenTo openTo, int wanted) {
        if (wanted != 0) {
            try {
                return bind(row, openTo, wanted);
            } catch (IOException e) {
                log.info("port {} is not free: {}", wanted, e.getMessage());
            }
        }
        Set<Integer> taken = new HashSet<>();
        for (TunnelPort port : store.tunnelPorts().join()) taken.add(port.number());
        for (int number = FIRST_PORT; number <= LAST_PORT; number++) {
            if (taken.contains(number)) continue;
            try {
                return bind(row, openTo, number);
            } catch (IOException e) {
                log.debug("port {} is not free: {}", number, e.getMessage());
            }
        }
        throw new PortException("No port from " + FIRST_PORT + " to " + LAST_PORT + " is free.");
    }

    /** Opens both sockets or none. */
    private Sockets bind(TunnelRow row, OpenTo openTo, int number) throws IOException {
        if (openTo == OpenTo.NETWORK) requireNetwork();
        InetAddress address = openTo == OpenTo.NETWORK ? network : InetAddress.getLoopbackAddress();
        Tunnel tunnel = tunnels.tunnel(row);
        ChannelGroup connections = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE, true);
        ServerBootstrap tcp = new ServerBootstrap()
                .group(acceptor, loops)
                .channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.TCP_NODELAY, true)
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                .childHandler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        if (!limit.test(channel)) {
                            channel.close();
                            return;
                        }
                        all.add(channel);
                        connections.add(channel);
                        channel.pipeline().addLast(new TcpTool(tunnel));
                    }
                });
        Channel listening = opened(tcp.bind(address, number));
        try {
            Channel datagrams = opened(new Bootstrap().group(loops).channel(NioDatagramChannel.class)
                    .option(ChannelOption.RECVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(MAX_DATAGRAM))
                    .handler(new UdpTool(tunnel)).bind(address, number));
            all.add(listening);
            all.add(datagrams);
            log.info("{}/{}: TCP and UDP port {} open to {}", row.deviceId(), row.tunnelId(), number, openTo.word());
            return new Sockets(listening, datagrams, connections);
        } catch (IOException e) {
            listening.close().awaitUninterruptibly();
            throw e;
        }
    }

    private static Channel opened(ChannelFuture bound) throws IOException {
        bound.awaitUninterruptibly();
        if (!bound.isSuccess()) throw new IOException(bound.cause().getMessage(), bound.cause());
        return bound.channel();
    }

    /** Closes the port and its connections, and waits until the number is free. */
    private void close(Key key) {
        Sockets sockets = open.remove(key);
        if (sockets == null) return;
        sockets.tcp.close().awaitUninterruptibly();
        sockets.udp.close().awaitUninterruptibly();
        sockets.connections.close().awaitUninterruptibly();
        log.info("{}/{}: TCP and UDP port closed", key.deviceId, key.tunnelId);
    }

    private void removeDevice(String deviceId) {
        try {
            thread.execute(() -> {
                for (Key key : Set.copyOf(states.keySet())) {
                    if (!key.deviceId.equals(deviceId)) continue;
                    close(key);
                    states.remove(key);
                }
            });
        } catch (RejectedExecutionException e) {
            log.debug("the server is stopping, its ports close anyway");
        }
    }

    /** Opens and closes no more ports. The open ones are closed by the owner of the sockets. */
    @Override
    public void close() {
        thread.shutdown();
    }
}
