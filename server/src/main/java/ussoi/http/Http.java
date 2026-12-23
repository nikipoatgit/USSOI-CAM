package ussoi.http;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;

import java.nio.charset.StandardCharsets;

/** Sending responses. */
final class Http {
    static FullHttpResponse response(int status, String type, byte[] body) {
        FullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1,
                HttpResponseStatus.valueOf(status), Unpooled.wrappedBuffer(body));
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, type).set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        return response;
    }

    static FullHttpResponse text(int status, String body) {
        return response(status, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    static FullHttpResponse json(Reply reply) {
        FullHttpResponse response = response(reply.status(), "application/json",
                reply.body().toString().getBytes(StandardCharsets.UTF_8));
        if (reply.cookie() != null) response.headers().set(HttpHeaderNames.SET_COOKIE, reply.cookie());
        return response;
    }

    static void send(Channel channel, HttpRequest request, FullHttpResponse response) {
        HttpHeaders headers = response.headers();
        headers.set("X-Content-Type-Options", "nosniff").set("X-Frame-Options", "DENY")
                .set("Referrer-Policy", "no-referrer");
        HttpUtil.setContentLength(response, response.content().readableBytes());
        if (request.method().equals(HttpMethod.HEAD)) response.content().clear();
        boolean keepAlive = HttpUtil.isKeepAlive(request);
        HttpUtil.setKeepAlive(response, keepAlive);
        ChannelFuture sent = channel.writeAndFlush(response);
        if (!keepAlive) sent.addListener(ChannelFutureListener.CLOSE);
    }

    private Http() {}
}
