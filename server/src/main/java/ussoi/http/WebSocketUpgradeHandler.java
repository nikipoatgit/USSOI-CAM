package ussoi.http;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker;
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshakerFactory;
import io.netty.handler.timeout.IdleStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Version;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.browse.BrowseSession;
import ussoi.browse.DownloadRegistry;
import ussoi.db.DeviceStore;
import ussoi.db.UserStore;
import ussoi.device.Browser;
import ussoi.device.DeviceRegistry;
import ussoi.device.DeviceSession;
import ussoi.device.Peer;
import ussoi.mcp.PhoneSockets;
import ussoi.relay.RelayRegistry;
import ussoi.relay.RelaySocket;
import ussoi.shell.Shell;
import ussoi.tunnel.TunnelRegistry;
import ussoi.tunnel.TunnelSocket;
import ussoi.v1.Envelope;
import ussoi.ws.CloseCode;
import ussoi.ws.ControlSocket;
import ussoi.ws.LoginSocketRegistry;
import ussoi.ws.SocketHandler;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Decides who may open a WebSocket. The check is finished before the handshake is answered. A refused client still gets
 * the handshake, followed at once by the close code, because a browser cannot read an HTTP status. {@link HttpHandler}
 * passes every upgrade request to it. proto/README.md describes the sockets.
 */
public final class WebSocketUpgradeHandler {
    /** In bytes, like all limits here. For what phones and serial tools send. */
    private static final int MAX_FRAME = 1024 * 1024;
    /**
     * Browsers send commands and SDP, which are much smaller. What a browser sends goes on to the phone's slow link.
     */
    private static final int MAX_BROWSER_MESSAGE = 64 * 1024;
    /** Of a shell, and of a browser that looks at the data of a phone. */
    private static final int MAX_SMALL_MESSAGE = 32 * 1024;
    /** Of a phone that answers with folders, contacts or messages. */
    private static final int MAX_LIST = 256 * 1024;
    /** In characters. */
    private static final int MAX_LINK_ID = 64;
    private static final int MAX_DOWNLOAD_FRAME = 64 * 1024;
    private static final Logger log = LoggerFactory.getLogger(WebSocketUpgradeHandler.class);

    /**
     * The result of a check: the handler for the socket and its limits. A refusal is one too, with a handler that
     * closes.
     *
     * @param wholeMessages joins the frames of a message before the handler gets it; false for raw serial bytes
     * @param maxMessage in bytes
     * @param stillValid asked again after opening: the login or the access may have ended while the socket was being
     *     set up
     * @param endCode close code if it is no longer valid
     */
    private record Verdict(SocketHandler handler, boolean wholeMessages, int maxMessage,
                           Supplier<CompletableFuture<Boolean>> stillValid, int endCode) {
        Verdict(SocketHandler handler, boolean wholeMessages, int maxMessage, Supplier<CompletableFuture<Boolean>> stillValid) {
            this(handler, wholeMessages, maxMessage, stillValid, CloseCode.LOGIN_AGAIN);
        }
    }

    private final UserStore users;
    private final DeviceStore store;
    private final DeviceRegistry devices;
    private final TunnelRegistry tunnels;
    private final RelayRegistry<Shell> shells;
    private final RelayRegistry<BrowseSession> browseSessions;
    private final DownloadRegistry downloads;
    private final LoginSocketRegistry logins;
    private final PhoneSockets agents;

    public WebSocketUpgradeHandler(UserStore users, DeviceStore store, DeviceRegistry devices, TunnelRegistry tunnels,
                                   RelayRegistry<Shell> shells, RelayRegistry<BrowseSession> browseSessions,
                                   DownloadRegistry downloads, LoginSocketRegistry logins,
                                   PhoneSockets agents) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.tunnels = tunnels;
        this.shells = shells;
        this.browseSessions = browseSessions;
        this.downloads = downloads;
        this.logins = logins;
        this.agents = agents;
    }

    /**
     * Checks the request and opens the socket, or refuses it. Returns at once; the rest follows on the event loop of
     * the connection. An unknown path gets a 404.
     *
     * @param request kept until the check is done
     */
    void upgrade(ChannelHandlerContext ctx, FullHttpRequest request, QueryStringDecoder uri, ClientInfo client) {
        CompletableFuture<Verdict> check = switch (uri.path()) {
            case "/ws/device/control" -> phoneControl(request, protocol(uri));
            case "/ws/device/tunnel" -> phoneTunnel(request, parameter(uri, "tunnelId"), parameter(uri, "linkId"));
            case "/ws/device/shell" -> phoneRelay(request, MAX_SMALL_MESSAGE,
                    device -> agents.ofPhone(parameter(uri, "shellId"), device).or(() -> shells.ofPhone(parameter(uri, "shellId"), device)));
            case "/ws/device/browse" -> phoneRelay(request, MAX_LIST,
                    device -> agents.ofPhone(parameter(uri, "browseSessionId"), device).or(() -> browseSessions.ofPhone(parameter(uri, "browseSessionId"), device)));
            case "/ws/device/download" -> phoneRelay(request, MAX_DOWNLOAD_FRAME,
                    device -> agents.ofPhone(parameter(uri, "downloadId"), device).or(() -> downloads.ofPhone(parameter(uri, "downloadId"), device)));
            case "/ws/admin/shell" -> adminRelay(SessionCookie.read(request, client.secure()), shells, parameter(uri, "shellId"));
            case "/ws/admin/browse" -> adminRelay(SessionCookie.read(request, client.secure()), browseSessions,
                    parameter(uri, "browseSessionId"));
            case "/ws/browser/control" -> browserControl(SessionCookie.read(request, client.secure()),
                    parameter(uri, "deviceId"), protocol(uri));
            case "/ws/tunnel" -> serialTool(parameter(uri, "token"), parameter(uri, "mode"));
            default -> null;
        };
        if (check == null) {
            HttpResponses.send(ctx.channel(), request, HttpResponses.text(404, "There is no such socket."));
            return;
        }
        if (!request.method().equals(HttpMethod.GET) || !request.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_KEY)
                || !request.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_VERSION)) {
            // Netty would throw at the handshake, when nothing can answer any more.
            HttpResponses.send(ctx.channel(), request,
                    HttpResponses.text(400, "This is not a valid WebSocket request."));
            return;
        }
        request.retain();
        check.whenCompleteAsync((verdict, error) -> {
            try {
                if (error != null) {
                    log.error("{} check failed", uri.path(), error);
                    HttpResponses.send(ctx.channel(), request,
                            HttpResponses.text(503, "The server had an internal error."));
                } else {
                    accept(ctx, request, uri.path(), verdict);
                }
            } finally {
                request.release();
            }
        }, ctx.executor());
    }

    /**
     * Turns the HTTP connection into a WebSocket: changes the pipeline, answers the handshake and starts the handler.
     */
    private static void accept(ChannelHandlerContext ctx, FullHttpRequest request, String path, Verdict verdict) {
        Channel channel = ctx.channel();
        if (!channel.isActive()) return;
        WebSocketServerHandshaker handshaker = new WebSocketServerHandshakerFactory(
                "ws://" + request.headers().get(HttpHeaderNames.HOST, "localhost") + path, null, false, verdict.maxMessage)
                .newHandshaker(request);
        if (handshaker == null) {
            WebSocketServerHandshakerFactory.sendUnsupportedVersionResponse(channel);
            return;
        }
        ctx.pipeline().replace(HttpHandler.IDLE, HttpHandler.IDLE, new IdleStateHandler(SocketHandler.SILENCE_LIMIT_S, 0, 0));
        ctx.pipeline().remove(RequestDeadline.class);
        ctx.pipeline().addLast(verdict.handler);
        if (verdict.wholeMessages) {
            ctx.pipeline().addBefore(ctx.name(), "messages", new WebSocketFrameAggregator(verdict.maxMessage));
        }
        ChannelHandlerContext socketContext = ctx.pipeline().context(verdict.handler);
        ctx.pipeline().remove(ctx.name());
        handshaker.handshake(channel, request).addListener(done -> {
            if (!done.isSuccess()) {
                channel.close();
                return;
            }
            verdict.handler.start(socketContext);
            verdict.stillValid.get().whenComplete((valid, error) -> {
                if (error == null && !valid) SocketHandler.close(channel, verdict.endCode, "login is no longer valid");
            });
        });
    }

    /**
     * The control socket of a phone, by its device token. The version comes first: a phone keeps its token when it or
     * the server is updated.
     */
    private CompletableFuture<Verdict> phoneControl(HttpRequest request, int protocol) {
        String problem = Version.problemWithApp(protocol);
        if (problem != null) {
            log.warn("a phone with protocol version {} was refused: {}", protocol, problem);
            return CompletableFuture.completedFuture(refuse(CloseCode.WRONG_VERSION, problem));
        }
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenApply(found -> {
            if (found.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "device token is not valid");
            return new Verdict(phoneSocket(devices.session(found.get()), protocol), true, MAX_FRAME, () -> tokenWorks(tokenHash));
        });
    }

    private static SocketHandler phoneSocket(DeviceSession device, int protocol) {
        return new ControlSocket(new ControlSocket.Endpoint() {
            @Override
            public void opened(Peer peer) {
                device.phoneConnected(peer);
            }

            @Override
            public void received(Peer peer, Envelope envelope) {
                device.fromPhone(peer, envelope);
            }

            @Override
            public void closed(Peer peer) {
                device.phoneDisconnected(peer);
            }
        }, protocol);
    }

    private CompletableFuture<Boolean> tokenWorks(String deviceTokenHash) {
        return store.deviceByToken(deviceTokenHash).thenApply(Optional::isPresent);
    }

    /**
     * The serial bytes of one tunnel of a phone. An unknown tunnel is added.
     *
     * @param linkId the link this socket is a path of, or empty for one that carries the raw bytes
     */
    private CompletableFuture<Verdict> phoneTunnel(HttpRequest request, String tunnelId, String linkId) {
        if (linkId.length() > MAX_LINK_ID) {
            return CompletableFuture.completedFuture(refuse(CloseCode.UNKNOWN_TARGET, "linkId is not valid"));
        }
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenCompose(device -> {
            if (device.isEmpty()) {
                return CompletableFuture.completedFuture(refuse(CloseCode.LOGIN_AGAIN, "device token is not valid"));
            }
            return tunnels.ensure(device.get().deviceId(), tunnelId).thenApply(row -> row.isEmpty()
                    ? refuse(CloseCode.UNKNOWN_TARGET, "tunnelId is not valid")
                    : new Verdict(linkId.isEmpty() ? new TunnelSocket(tunnels.tunnel(row.get()), TunnelSocket.Mode.PHONE, null)
                            : new TunnelSocket(tunnels.tunnel(row.get()), linkId), !linkId.isEmpty(), MAX_FRAME,
                            () -> tokenWorks(tokenHash)));
        });
    }

    /**
     * For what the phone was asked to open: a shell, browsing or a download.
     *
     * @param find gives it for a device id, if it belongs to this phone
     */
    private CompletableFuture<Verdict> phoneRelay(HttpRequest request, int maxMessage, Function<String, Optional<? extends RelaySocket.Target>> find) {
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenApply(device -> {
            if (device.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "device token is not valid");
            Optional<? extends RelaySocket.Target> target = find.apply(device.get().deviceId());
            if (target.isEmpty()) return refuse(CloseCode.UNKNOWN_TARGET, "this id is not valid or has ended");
            return new Verdict(RelaySocket.ofPhone(target.get()), true, maxMessage, () -> tokenWorks(tokenHash));
        });
    }

    /** Only for the login that opened it through the API, which has checked the password. */
    private CompletableFuture<Verdict> adminRelay(String sessionToken, RelayRegistry<?> relays, String id) {
        String tokenHash = Tokens.hash(sessionToken);
        return users.findSession(tokenHash).thenApply(session -> {
            if (session.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "please log in");
            Optional<? extends RelaySocket.Target> target = relays.ofLogin(id, tokenHash);
            if (target.isEmpty() || session.get().role() != Role.ADMIN) {
                return refuse(CloseCode.UNKNOWN_TARGET, "this id is not valid or has ended");
            }
            return new Verdict(RelaySocket.ofBrowser(target.get(), session.get(), logins), true, MAX_SMALL_MESSAGE,
                    () -> users.findSession(tokenHash).thenApply(Optional::isPresent));
        });
    }

    /** The control socket of a page that shows one phone. The user must be allowed to enter the room of the phone. */
    private CompletableFuture<Verdict> browserControl(String sessionToken, String deviceId, int protocol) {
        // The page comes from this server, so another version means that it was open during an update.
        if (protocol != Version.PROTOCOL) {
            return CompletableFuture.completedFuture(refuse(CloseCode.WRONG_VERSION, "reload the page"));
        }
        String tokenHash = Tokens.hash(sessionToken);
        return users.findSession(tokenHash).thenCompose(session -> {
            if (session.isEmpty()) {
                return CompletableFuture.completedFuture(refuse(CloseCode.LOGIN_AGAIN, "please log in"));
            }
            return store.deviceOf(session.get().userId(), deviceId).thenApply(device -> device.isEmpty()
                    ? refuse(CloseCode.UNKNOWN_TARGET, "there is no such device")
                    : new Verdict(browserSocket(session.get(), devices.session(device.get())), true, MAX_BROWSER_MESSAGE,
                            () -> users.findSession(tokenHash).thenCombine(store.deviceOf(session.get().userId(), deviceId),
                                    (login, still) -> login.isPresent() && still.isPresent()),
                            CloseCode.CHECK_AGAIN)); // the next try says which of the two it was
        });
    }

    private SocketHandler browserSocket(UserStore.Session login, DeviceSession device) {
        return new ControlSocket(new ControlSocket.Endpoint() {
            private Browser browser;

            @Override
            public void opened(Peer peer) {
                browser = new Browser("p-" + Tokens.random(9), login.userId(), login.role(), peer);
                logins.add(peer, login);
                device.browserConnected(browser);
            }

            @Override
            public void received(Peer peer, Envelope envelope) {
                device.fromBrowser(browser, envelope);
            }

            @Override
            public void closed(Peer peer) {
                logins.remove(peer);
                device.browserDisconnected(browser);
            }
        }, Version.PROTOCOL);
    }

    /**
     * A serial tool, by the token of a tunnel. It has no login.
     *
     * @param mode "control" may also write to the phone, "listen" only reads
     */
    private CompletableFuture<Verdict> serialTool(String token, String mode) {
        TunnelSocket.Mode access = switch (mode) {
            case "control" -> TunnelSocket.Mode.CONTROL;
            case "listen" -> TunnelSocket.Mode.LISTEN;
            default -> null;
        };
        if (access == null) {
            return CompletableFuture.completedFuture(
                    refuse(CloseCode.UNKNOWN_TARGET, "mode must be control or listen"));
        }
        return store.tunnelByToken(token).thenApply(found -> found.isEmpty()
                ? refuse(CloseCode.UNKNOWN_TARGET, "there is no such tunnel")
                : new Verdict(new TunnelSocket(tunnels.tunnel(found.get().tunnel()), access, found.get().userId()), false, MAX_FRAME,
                        () -> store.tunnelByToken(token).thenApply(Optional::isPresent)));
    }

    /** Opens the socket only to close it with this code. */
    private static Verdict refuse(int code, String reason) {
        return new Verdict(new SocketHandler() {
            @Override
            protected void opened(Channel channel) {
                log.info("socket refused: {}", reason);
                close(channel, code, reason);
            }

            @Override
            protected void received(Channel channel, ByteBuf payload) {}

            @Override
            protected void closed(Channel channel) {}
        }, false, MAX_FRAME, () -> CompletableFuture.completedFuture(true));
    }

    /** Hash of the Bearer token. A missing one hashes to something no device has. */
    private static String bearerHash(HttpRequest request) {
        String header = request.headers().get(HttpHeaderNames.AUTHORIZATION, "");
        return Tokens.hash(header.startsWith("Bearer ") ? header.substring(7) : "");
    }

    /** The protocol version the peer speaks, or 0 if it names none. */
    private static int protocol(QueryStringDecoder uri) {
        String text = parameter(uri, "protocol");
        return text.matches("\\d{1,6}") ? Integer.parseInt(text) : 0;
    }

    /** The first value of a query parameter, or an empty string. */
    private static String parameter(QueryStringDecoder uri, String name) {
        return uri.parameters().getOrDefault(name, List.of("")).getFirst();
    }
}
