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
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.UserStore;
import ussoi.device.Browser;
import ussoi.device.DeviceSession;
import ussoi.device.Devices;
import ussoi.device.Peer;
import ussoi.shell.ShellSocket;
import ussoi.shell.Shells;
import ussoi.tunnel.TunnelSocket;
import ussoi.tunnel.Tunnels;
import ussoi.v1.Envelope;
import ussoi.ws.CloseCode;
import ussoi.ws.ControlSocket;
import ussoi.ws.OpenLogins;
import ussoi.ws.SocketHandler;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Decides who may open a WebSocket. The check is finished before the handshake is answered. A refused client
 * still gets the handshake, followed at once by the close code, because a browser cannot read an HTTP status.
 */
public final class SocketGate {
    private static final int MAX_FRAME = 1024 * 1024;
    /** Browsers send commands and SDP, which are much smaller. What a browser sends goes on to the phone's slow link. */
    private static final int MAX_BROWSER_MESSAGE = 64 * 1024;
    private static final int MAX_SHELL_MESSAGE = 32 * 1024;
    private static final Logger log = LoggerFactory.getLogger(SocketGate.class);

    /** stillValid is asked again after opening: the login or the access may have ended while the socket was being set up. */
    private record Verdict(SocketHandler handler, boolean wholeMessages, int maxMessage,
                           Supplier<CompletableFuture<Boolean>> stillValid, int endCode) {
        Verdict(SocketHandler handler, boolean wholeMessages, int maxMessage, Supplier<CompletableFuture<Boolean>> stillValid) {
            this(handler, wholeMessages, maxMessage, stillValid, CloseCode.LOGIN_AGAIN);
        }
    }

    private final UserStore users;
    private final DeviceStore store;
    private final Devices devices;
    private final Tunnels tunnels;
    private final Shells shells;
    private final OpenLogins logins;

    public SocketGate(UserStore users, DeviceStore store, Devices devices, Tunnels tunnels, Shells shells, OpenLogins logins) {
        this.users = users;
        this.store = store;
        this.devices = devices;
        this.tunnels = tunnels;
        this.shells = shells;
        this.logins = logins;
    }

    void upgrade(ChannelHandlerContext ctx, FullHttpRequest request, QueryStringDecoder uri, Client client) {
        CompletableFuture<Verdict> check = switch (uri.path()) {
            case "/ws/device/control" -> phoneControl(request);
            case "/ws/device/data" -> phoneData(request, parameter(uri, "tunnelId"));
            case "/ws/device/shell" -> phoneShell(request, parameter(uri, "shellId"));
            case "/ws/admin/shell" -> adminShell(SessionCookie.read(request, client.secure()), parameter(uri, "shellId"));
            case "/ws/user" -> browser(SessionCookie.read(request, client.secure()), parameter(uri, "deviceId"));
            case "/ws/data" -> serialTool(parameter(uri, "token"), parameter(uri, "mode"));
            default -> null;
        };
        if (check == null) {
            Http.send(ctx.channel(), request, Http.text(404, "There is no such socket."));
            return;
        }
        if (!request.method().equals(HttpMethod.GET) || !request.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_KEY)
                || !request.headers().contains(HttpHeaderNames.SEC_WEBSOCKET_VERSION)) {
            // Netty would throw at the handshake, when nothing can answer any more.
            Http.send(ctx.channel(), request, Http.text(400, "This is not a valid WebSocket request."));
            return;
        }
        request.retain();
        check.whenCompleteAsync((verdict, error) -> {
            try {
                if (error != null) {
                    log.error("{} check failed", uri.path(), error);
                    Http.send(ctx.channel(), request, Http.text(503, "The server had an internal error."));
                } else {
                    accept(ctx, request, uri.path(), verdict);
                }
            } finally {
                request.release();
            }
        }, ctx.executor());
    }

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

    private CompletableFuture<Verdict> phoneControl(HttpRequest request) {
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenApply(found -> {
            if (found.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "device token is not valid");
            return new Verdict(phoneSocket(devices.session(found.get())), true, MAX_FRAME, () -> tokenWorks(tokenHash));
        });
    }

    private static SocketHandler phoneSocket(DeviceSession device) {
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
        });
    }

    private CompletableFuture<Boolean> tokenWorks(String deviceTokenHash) {
        return store.deviceByToken(deviceTokenHash).thenApply(Optional::isPresent);
    }

    private CompletableFuture<Verdict> phoneData(HttpRequest request, String tunnelId) {
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenCompose(device -> {
            if (device.isEmpty()) {
                return CompletableFuture.completedFuture(refuse(CloseCode.LOGIN_AGAIN, "device token is not valid"));
            }
            return tunnels.ensure(device.get().deviceId(), tunnelId).thenApply(row -> row.isEmpty()
                    ? refuse(CloseCode.UNKNOWN_TARGET, "tunnelId is not valid")
                    : new Verdict(new TunnelSocket(tunnels.tunnel(row.get()), TunnelSocket.Mode.PHONE, null), false, MAX_FRAME,
                            () -> tokenWorks(tokenHash)));
        });
    }

    private CompletableFuture<Verdict> phoneShell(HttpRequest request, String shellId) {
        String tokenHash = bearerHash(request);
        return store.deviceByToken(tokenHash).thenApply(device -> {
            if (device.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "device token is not valid");
            return shells.ofPhone(shellId, device.get().deviceId())
                    .map(shell -> new Verdict(ShellSocket.ofPhone(shell), true, MAX_SHELL_MESSAGE, () -> tokenWorks(tokenHash)))
                    .orElseGet(() -> refuse(CloseCode.UNKNOWN_TARGET, "there is no such shell"));
        });
    }

    /** Only for the login that opened the shell through the API, which has checked the password. */
    private CompletableFuture<Verdict> adminShell(String sessionToken, String shellId) {
        String tokenHash = Tokens.hash(sessionToken);
        return users.findSession(tokenHash).thenApply(session -> {
            if (session.isEmpty()) return refuse(CloseCode.LOGIN_AGAIN, "please log in");
            return shells.ofLogin(shellId, tokenHash).filter(shell -> session.get().role() == Role.ADMIN)
                    .map(shell -> new Verdict(ShellSocket.ofBrowser(shell, session.get(), logins), true, MAX_SHELL_MESSAGE,
                            () -> users.findSession(tokenHash).thenApply(Optional::isPresent)))
                    .orElseGet(() -> refuse(CloseCode.UNKNOWN_TARGET, "there is no such shell"));
        });
    }

    private CompletableFuture<Verdict> browser(String sessionToken, String deviceId) {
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
        });
    }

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

    private static String parameter(QueryStringDecoder uri, String name) {
        return uri.parameters().getOrDefault(name, List.of("")).getFirst();
    }
}
