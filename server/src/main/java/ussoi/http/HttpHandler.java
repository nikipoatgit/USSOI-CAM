package ussoi.http;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.Config.Proxy;
import ussoi.Text;
import ussoi.Version;
import ussoi.auth.Role;
import ussoi.browse.Download;
import ussoi.browse.Downloads;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The last handler of an HTTP connection: sends each request to the sockets, the API, or the web files. There is one
 * for each connection. It runs on the event loop of the connection and never blocks it. {@link SocketGate} removes it
 * when the connection becomes a WebSocket.
 */
public final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    /** Name of the idle handler in the pipeline. {@link SocketGate} replaces it for a WebSocket. */
    public static final String IDLE = "idle";
    /** The one API path that is a GET. */
    private static final String DOWNLOAD = "/api/admin/browse/file";
    private static final Logger log = LoggerFactory.getLogger(HttpHandler.class);

    /**
     * What all connections of one port share.
     *
     * @param proxy whose headers are believed, see {@link Client}
     * @param redirectPort the TLS port to send plain HTTP to, or 0
     */
    public record Shared(Routes routes, SocketGate sockets, Downloads downloads, StaticFiles site, Proxy proxy, int redirectPort) {}

    private final Shared shared;
    /** The download this connection is busy with, or null. */
    private volatile DownloadAnswer download;

    public HttpHandler(Shared shared) {
        this.shared = shared;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        Channel channel = ctx.channel();
        channel.pipeline().get(RequestDeadline.class).requestComplete();
        if (!Http.begin(channel)) {
            log.debug("closing a connection that did not wait for its answer");
            ctx.close();
            return;
        }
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
            } else if (path.equals(DOWNLOAD)) {
                download(channel, request, uri, client);
            } else {
                api(channel, request, path, client);
            }
        } else if (request.method().equals(HttpMethod.GET) || request.method().equals(HttpMethod.HEAD)) {
            respondLater(channel, request, shared.site.serve(path, request.headers().get(HttpHeaderNames.ACCEPT_ENCODING, "")));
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

    /** The only GET of the API: browsers save a file while it arrives only from an ordinary link. */
    private void download(Channel channel, FullHttpRequest request, QueryStringDecoder uri, Client client) {
        if (!request.method().equals(HttpMethod.GET)) {
            Http.send(channel, request, Http.json(Reply.error(405, "Use GET.")));
            return;
        }
        String id = uri.parameters().getOrDefault("downloadId", List.of("")).getFirst();
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        shared.routes.authorize(Role.ADMIN, SessionCookie.read(request, client.secure()))
                .thenApply(session -> shared.downloads.ofLogin(id, session.tokenHash())
                        .orElseThrow(() -> new ApiException(404, "This download has ended. Start it again.")))
                .whenCompleteAsync((found, error) -> {
                    if (error != null) Http.send(channel, keepAlive, Http.json(Routes.failure(DOWNLOAD, error)));
                    else pass(found, channel, keepAlive);
                }, channel.eventLoop());
    }

    /** Joins the download to this connection. */
    private void pass(Download found, Channel channel, boolean keepAlive) {
        if (!channel.isActive()) return;  // the browser may still try again
        download = new DownloadAnswer(found, channel, keepAlive, () -> download = null);
        found.attach(download);
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        DownloadAnswer running = download;
        if (running != null) running.download.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        DownloadAnswer running = download;
        if (running != null) running.browserLeft();
        ctx.fireChannelInactive();
    }

    /** Sends the answer when the work is done, from any thread. Keeps the request until then. */
    private static void respondLater(Channel channel, FullHttpRequest request, CompletableFuture<FullHttpResponse> work) {
        request.retain();
        work.whenComplete((response, error) -> {
            if (error != null) log.error("request failed", error);
            Http.send(channel, request, error == null ? response : Http.text(500, "The server had an internal error."));
            request.release();
        });
    }

    /** Sends the browser to the same address on HTTPS. The Host header comes from outside, so an odd one is refused. */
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
        // Netty does not look at a slow download that is still moving until the second event.
        if (!(event instanceof IdleStateEvent idle) || idle.isFirst()) return;
        DownloadAnswer running = download;
        if (running == null || !running.waitsForPhone()) ctx.close();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("connection error: {}", cause.toString());
        ctx.close();
    }
}
