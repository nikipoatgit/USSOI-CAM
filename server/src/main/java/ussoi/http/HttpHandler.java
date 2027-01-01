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
import ussoi.TextUtils;
import ussoi.Version;
import ussoi.auth.Role;
import ussoi.browse.Download;
import ussoi.browse.DownloadRegistry;
import ussoi.mcp.McpEndpoint;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The last handler of an HTTP connection: sends each request to the sockets, the API, or the web files. There is one
 * for each connection. It runs on the event loop of the connection and never blocks it. {@link WebSocketUpgradeHandler}
 * removes it when the connection becomes a WebSocket.
 */
public final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
    /** Name of the idle handler in the pipeline. {@link WebSocketUpgradeHandler} replaces it for a WebSocket. */
    public static final String IDLE = "idle";
    /** Followed by the token of a link. */
    private static final String MCP = "/mcp/";
    /** The one API path that is a GET. */
    private static final String DOWNLOAD = "/api/admin/browse/download-file";
    private static final Logger log = LoggerFactory.getLogger(HttpHandler.class);

    /**
     * What all connections of one port share.
     *
     * @param proxy whose headers are believed, see {@link ClientInfo}
     * @param redirectPort the TLS port to send plain HTTP to, or 0
     */
    public record Shared(Routes routes, WebSocketUpgradeHandler sockets, DownloadRegistry downloads, StaticFiles site,
            McpEndpoint mcp, Proxy proxy, int redirectPort) {}

    private final Shared shared;
    /** The download this connection is busy with, or null. */
    private volatile DownloadResponse download;

    public HttpHandler(Shared shared) {
        this.shared = shared;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
        Channel channel = ctx.channel();
        channel.pipeline().get(RequestDeadline.class).requestComplete();
        if (!HttpResponses.begin(channel)) {
            log.debug("closing a connection that did not wait for its answer");
            ctx.close();
            return;
        }
        if (!request.decoderResult().isSuccess()) {
            HttpResponses.send(channel, request, HttpResponses.text(400, "Bad request"));
            return;
        }
        QueryStringDecoder uri = new QueryStringDecoder(request.uri());
        String path;
        try {
            path = uri.path();
            uri.parameters();  // decoded and kept here, so a bad query is refused before anyone uses it
        } catch (IllegalArgumentException e) {
            HttpResponses.send(channel, request, HttpResponses.text(400, "Bad request"));
            return;
        }
        ClientInfo client = ClientInfo.of(channel, request, shared.proxy);
        boolean upgrade = request.headers().contains(HttpHeaderNames.UPGRADE, HttpHeaderValues.WEBSOCKET, true);

        if (path.equals("/healthz")) {
            HttpResponses.send(channel, request, HttpResponses.json(ApiResponse.of(
                    ApiResponse.object().put("ok", true).put("version", Version.SERVER))));
        } else if (shared.redirectPort != 0 && !client.secure()) {
            redirect(channel, request);
        } else if (path.startsWith(MCP)) {
            mcp(channel, request, path.substring(MCP.length()), client);
        } else if (path.startsWith("/.well-known/oauth-") || path.startsWith("/.well-known/openid-")) {
            // AI agents ask here whether /mcp/ has a login. The page of the web UI would confuse them.
            HttpResponses.send(channel, request, HttpResponses.text(404, "Not found"));
        } else if (upgrade || path.startsWith("/api/")) {
            if (!ClientInfo.sameOrigin(request)) {
                log.warn("cross-origin request to {} refused", TextUtils.clean(path, 200));
                HttpResponses.send(channel, request,
                        HttpResponses.json(ApiResponse.error(403, "Requests from other sites are not allowed.")));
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
            HttpResponses.send(channel, request, HttpResponses.text(405, "Method not allowed"));
        }
    }

    private void api(Channel channel, FullHttpRequest request, String path, ClientInfo client) {
        if (!request.method().equals(HttpMethod.POST)) {
            HttpResponses.send(channel, request, HttpResponses.json(ApiResponse.error(405, "Use POST.")));
            return;
        }
        respondLater(channel, request, shared.routes.dispatch(path, request.content().toString(StandardCharsets.UTF_8),
                SessionCookie.read(request, client.secure()), client).thenApply(HttpResponses::json));
    }

    /** An AI agent. The path holds its secret, so it is never logged. */
    private void mcp(Channel channel, FullHttpRequest request, String token, ClientInfo client) {
        if (!ClientInfo.sameOrigin(request)) {
            HttpResponses.send(channel, request,
                    HttpResponses.json(ApiResponse.error(403, "Requests from other sites are not allowed.")));
        } else if (request.method().equals(HttpMethod.GET)
                && !request.headers().get(HttpHeaderNames.ACCEPT, "").contains("text/event-stream")) {
            // A person who opened the link. Agents ask for an event stream here, which this server does not have.
            String link = (client.secure() ? "https://" : "http://") + request.headers().get(HttpHeaderNames.HOST, "") + MCP + token;
            respondLater(channel, request, shared.mcp.about(token, link).thenApply(text -> text.map(t -> HttpResponses.text(200, t))
                    .orElseGet(() -> HttpResponses.text(404, "This MCP link does not exist or is off. Ask an admin of the server."))));
        } else if (!request.method().equals(HttpMethod.POST)) {
            FullHttpResponse response = HttpResponses.text(405, "This is a link for AI agents (MCP). Add it to your agent.");
            response.headers().set(HttpHeaderNames.ALLOW, "POST");
            HttpResponses.send(channel, request, response);
        } else {
            respondLater(channel, request, shared.mcp.handle(token, request.headers().get("MCP-Protocol-Version"),
                    request.content().toString(StandardCharsets.UTF_8)).thenApply(answer -> answer.status() == 202
                    ? HttpResponses.text(202, "") : HttpResponses.json(answer)));
        }
    }

    /** The only GET of the API: browsers save a file while it arrives only from an ordinary link. */
    private void download(Channel channel, FullHttpRequest request, QueryStringDecoder uri, ClientInfo client) {
        if (!request.method().equals(HttpMethod.GET)) {
            HttpResponses.send(channel, request, HttpResponses.json(ApiResponse.error(405, "Use GET.")));
            return;
        }
        String id = uri.parameters().getOrDefault("downloadId", List.of("")).getFirst();
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        shared.routes.authorize(Role.ADMIN, SessionCookie.read(request, client.secure()))
                .thenApply(session -> shared.downloads.ofLogin(id, session.tokenHash())
                        .orElseThrow(() -> new ApiException(404, "This download has ended. Start it again.")))
                .whenCompleteAsync((found, error) -> {
                    if (error == null) pass(found, channel, keepAlive);
                    else HttpResponses.send(channel, keepAlive, HttpResponses.json(Routes.failure(DOWNLOAD, error)));
                }, channel.eventLoop());
    }

    /** Joins the download to this connection. */
    private void pass(Download found, Channel channel, boolean keepAlive) {
        if (!channel.isActive()) return;  // the browser may still try again
        download = new DownloadResponse(found, channel, keepAlive, () -> download = null);
        found.attach(download);
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) {
        DownloadResponse running = download;
        if (running != null) running.download.writabilityChanged();
        ctx.fireChannelWritabilityChanged();
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        DownloadResponse running = download;
        if (running != null) running.browserLeft();
        ctx.fireChannelInactive();
    }

    /** Sends the answer when the work is done, from any thread. Keeps the request until then. */
    private static void respondLater(Channel channel, FullHttpRequest request, CompletableFuture<FullHttpResponse> work) {
        request.retain();
        work.whenComplete((response, error) -> {
            if (error != null) log.error("request failed", error);
            HttpResponses.send(channel, request, error == null ? response
                    : HttpResponses.text(500, "The server had an internal error."));
            request.release();
        });
    }

    /** Sends the browser to the same address on HTTPS. The Host header comes from outside, so an odd one is refused. */
    private void redirect(Channel channel, FullHttpRequest request) {
        String host = request.headers().get(HttpHeaderNames.HOST, "").replaceFirst(":\\d+$", "");
        if (!host.matches("[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:.]+]") || !request.uri().startsWith("/")) {
            HttpResponses.send(channel, request, HttpResponses.text(400, "Bad request"));
            return;
        }
        String port = shared.redirectPort == 443 ? "" : ":" + shared.redirectPort;
        FullHttpResponse response = HttpResponses.text(308, "Use HTTPS");
        response.headers().set(HttpHeaderNames.LOCATION, "https://" + host + port + request.uri());
        HttpResponses.send(channel, request, response);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) {
        // Netty does not look at a slow download that is still moving until the second event.
        if (!(event instanceof IdleStateEvent idle) || idle.isFirst()) return;
        DownloadResponse running = download;
        if (running == null || !running.waitsForPhone()) ctx.close();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("connection error: {}", cause.toString());
        ctx.close();
    }
}
