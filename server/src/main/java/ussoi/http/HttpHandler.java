package ussoi.http;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Config.Proxy;
import ussoi.Text;
import ussoi.Version;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** The last handler of an HTTP connection: sends each request to the sockets, the API, or the web files. */
public final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    public static final String IDLE = "idle";
    private static final Logger log = LoggerFactory.getLogger(HttpHandler.class);

    /** What all connections share. redirectPort is the TLS port to send plain HTTP to, or 0. */
    public record Shared(Routes routes, SocketGate sockets, StaticSite site, Proxy proxy, int redirectPort) {}

    /** The web files with the thread pool that reads them. */
    public static final class StaticSite {
        private final StaticFiles files;
        private final Executor reader;

        public StaticSite(java.nio.file.Path root, Executor reader) {
            this.files = new StaticFiles(root);
            this.reader = reader;
        }
    }

    private final Shared shared;

    public HttpHandler(Shared shared) {
        this.shared = shared;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        Channel channel = ctx.channel();
        if (!request.decoderResult().isSuccess()) {
            Http.send(channel, request, Http.text(400, "Bad request"));
            return;
        }
        QueryStringDecoder uri = new QueryStringDecoder(request.uri());
        String path;
        try {
            path = uri.path();
            uri.parameters();  // decoded and kept here, so a bad query is refused before anyone uses it
        } catch (IllegalArgumentException e) {
            Http.send(channel, request, Http.text(400, "Bad request"));
            return;
        }
        Client client = Client.of(channel, request, shared.proxy);
        boolean upgrade = request.headers().contains(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET, true);

        if (path.equals("/healthz")) {
            Http.send(channel, request, Http.json(Reply.of(Reply.object().put("ok", true).put("version", Version.SERVER))));
        } else if (shared.redirectPort != 0 && !client.secure()) {
            redirect(channel, request);
        } else if (upgrade || path.startsWith("/api/")) {
            if (!Client.sameOrigin(request)) {
                log.warn("cross-origin request to {} refused", Text.clean(path, 200));
                Http.send(channel, request, Http.json(Reply.error(403, "Requests from other sites are not allowed.")));
            } else if (upgrade) {
                shared.sockets.upgrade(ctx, request, uri, client);
            } else {
                api(channel, request, path, client);
            }
        } else if (request.method().equals(HttpMethod.GET) || request.method().equals(HttpMethod.HEAD)) {
            respondLater(channel, request, CompletableFuture.supplyAsync(() -> shared.site.files.get(path), shared.site.reader));
        } else {
            Http.send(channel, request, Http.text(405, "Method not allowed"));
        }
    }

    private void api(Channel channel, FullHttpRequest request, String path, Client client) {
        if (!request.method().equals(HttpMethod.POST)) {
            Http.send(channel, request, Http.json(Reply.error(405, "Use POST.")));
            return;
        }
        respondLater(channel, request, shared.routes.dispatch(path, request.content().toString(StandardCharsets.UTF_8),
                SessionCookie.read(request, client.secure()), client).thenApply(Http::json));
    }

    private static void respondLater(Channel channel, FullHttpRequest request, CompletableFuture<FullHttpResponse> work) {
        request.retain();
        work.whenComplete((response, error) -> {
            if (error != null) log.error("request failed", error);
            Http.send(channel, request, error == null ? response : Http.text(500, "The server had an internal error."));
            request.release();
        });
    }

    private void redirect(Channel channel, FullHttpRequest request) {
        String host = request.headers().get(HttpHeaderNames.HOST, "").replaceFirst(":\\d+$", "");
        if (!host.matches("[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+]") || !request.uri().startsWith("/")) {
            Http.send(channel, request, Http.text(400, "Bad request"));
            return;
        }
        String port = shared.redirectPort == 443 ? "" : ":" + shared.redirectPort;
        FullHttpResponse response = Http.text(308, "Use HTTPS");
        response.headers().set(HttpHeaderNames.LOCATION, "https://" + host + port + request.uri());
        Http.send(channel, request, response);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
        if (event instanceof IdleStateEvent) ctx.close();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("connection error: {}", cause.toString());
        ctx.close();
    }
}
