package ussoi.http;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.AttributeKey;

import ussoi.Version;

import java.nio.charset.StandardCharsets;

/** Builds and sends HTTP responses, one request at a time. The methods may be called from any thread. */
final class HttpResponses {
    /** True on a channel from {@link #begin} until its answer is written. */
    private static final AttributeKey<Boolean> ANSWERING = AttributeKey.valueOf("ussoi.answering");

    /**
     * Marks the channel as busy with a request. False if the last request is not answered yet; the caller then closes
     * the connection. Without this a client could send thousands of requests, read no answer and fill the memory with
     * them. Browsers, phones and proxies wait for each answer.
     */
    static boolean begin(Channel channel) {
        return !Boolean.TRUE.equals(channel.attr(ANSWERING).getAndSet(true));
    }

    /**
     * A response that is not cached, unless the caller changes the header.
     *
     * @param type value of Content-Type
     * @param body used as it is, not copied, so nobody may change it later
     */
    static FullHttpResponse response(int status, String type, byte[] body) {
        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,
                HttpResponseStatus.valueOf(status), Unpooled.wrappedBuffer(body));
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, type).set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        return response;
    }

    static FullHttpResponse text(int status, String body) {
        return response(status, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    static FullHttpResponse json(ApiResponse apiResponse) {
        FullHttpResponse response = response(apiResponse.status(), "application/json",
                apiResponse.body().toString().getBytes(StandardCharsets.UTF_8));
        response.headers().set("X-USSOI-Version", Version.SERVER);  // tells an open page that the server was updated
        if (apiResponse.cookie() != null) response.headers().set(HttpHeaderNames.SET_COOKIE, apiResponse.cookie());
        return response;
    }

    /** Sets the headers that every answer needs: no guessing of types, no frames, no referrer. */
    static void protect(HttpHeaders headers) {
        headers.set("X-Content-Type-Options", "nosniff").set("X-Frame-Options", "DENY")
                .set("Referrer-Policy", "no-referrer");
    }

    /**
     * Sends the answer and ends the request. For a HEAD the body is left out, but its length is still sent.
     *
     * @param response taken over, not to be used again
     */
    static void send(Channel channel, HttpRequest request, FullHttpResponse response) {
        HttpUtil.setContentLength(response, response.content().readableBytes());
        if (request.method().equals(HttpMethod.HEAD)) response.content().clear();
        write(channel, HttpUtil.isKeepAlive(request), response);
    }

    /** The answer to a GET whose request is gone meanwhile. */
    static void send(Channel channel, boolean keepAlive, FullHttpResponse response) {
        HttpUtil.setContentLength(response, response.content().readableBytes());
        write(channel, keepAlive, response);
    }

    private static void write(Channel channel, boolean keepAlive, FullHttpResponse response) {
        protect(response.headers());
        HttpUtil.setKeepAlive(response, keepAlive);
        finish(channel, response, keepAlive);
    }

    /**
     * Sends the last part of an answer. Then it lets the next request in, or closes the connection.
     *
     * @param last taken over, not to be used again
     * @param keepAlive false closes the connection
     */
    static void finish(Channel channel, Object last, boolean keepAlive) {
        // The listeners come before the write: the client may have the answer, and send more, before this thread goes on.
        ChannelPromise sent = channel.newPromise();
        sent.addListener(done -> channel.attr(ANSWERING).set(false));
        if (!keepAlive) sent.addListener(ChannelFutureListener.CLOSE);
        channel.writeAndFlush(last, sent);
    }

    private HttpResponses() {}
}
