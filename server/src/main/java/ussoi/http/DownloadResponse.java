package ussoi.http;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import ussoi.TextUtils;
import ussoi.browse.Download;
import ussoi.v1.DownloadHeader;

import java.nio.charset.StandardCharsets;

/**
 * A file or folder of a phone as an HTTP answer. A failure in the middle closes the connection, so the browser sees it.
 * {@link HttpHandler} makes one for each download request, and {@link Download} calls it as the bytes arrive from the
 * phone.
 */
final class DownloadResponse implements Download.Receiver {
    /**
     * How much may wait for a slow browser. Above the upper mark the phone is not read until it falls below the lower
     * one.
     */
    private static final WriteBufferWaterMark BUFFER = new WriteBufferWaterMark(64 * 1024, 256 * 1024);
    private static final int MAX_NAME = 255;

    final Download download;
    private final Channel channel;
    private final boolean keepAlive;
    private final Runnable onEnd;
    /** The HTTP header is sent, so an error can no longer have a status of its own. */
    private boolean started;
    private volatile boolean over;

    /**
     * @param keepAlive whether the connection stays open after the answer
     * @param onEnd called on any thread once nothing more is written
     */
    DownloadResponse(Download download, Channel channel, boolean keepAlive, Runnable onEnd) {
        this.download = download;
        this.channel = channel;
        this.keepAlive = keepAlive;
        this.onEnd = onEnd;
    }

    /**
     * True while the browser is ready for more. The silence is then that of the phone, whose own socket is watched.
     * Else the browser takes nothing.
     */
    boolean waitsForPhone() {
        return !over && channel.isWritable();
    }

    void browserLeft() {
        download.browserLeft(this);
    }

    @Override
    public void start(DownloadHeader header) {
        started = true;
        channel.config().setWriteBufferWaterMark(BUFFER);
        HttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        HttpHeaders headers = response.headers();
        HttpResponses.protect(headers);
        headers.set(HttpHeaderNames.CONTENT_TYPE, "application/octet-stream").set(HttpHeaderNames.CACHE_CONTROL, "no-store")
                .set(HttpHeaderNames.CONTENT_DISPOSITION, disposition(header.getFileName()))
                .set("X-Accel-Buffering", "no");  // else nginx takes a whole gigabyte before the browser does
        if (header.hasSizeBytes()) HttpUtil.setContentLength(response, header.getSizeBytes());
        else HttpUtil.setTransferEncodingChunked(response, true);
        HttpUtil.setKeepAlive(response, keepAlive);
        channel.writeAndFlush(response);
    }

    @Override
    public void write(ByteBuf bytes) {
        channel.writeAndFlush(new DefaultHttpContent(bytes));
    }

    @Override
    public void complete() {
        end();
        HttpResponses.finish(channel, channel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT), keepAlive);
    }

    @Override
    public void fail(String reason) {
        end();
        if (started) channel.close();
        else HttpResponses.send(channel, keepAlive, HttpResponses.text(502, reason));
    }

    private void end() {
        over = true;
        onEnd.run();
    }

    @Override
    public boolean isWritable() {
        return channel.isWritable();
    }

    /**
     * The Content-Disposition header for a file to save. RFC 6266: a plain name for old clients, and the real one in
     * UTF-8.
     *
     * @param sent name from the phone, not trusted
     */
    static String disposition(String sent) {
        String name = TextUtils.clean(sent, MAX_NAME).replaceAll("[/\\\\]", "_");
        if (name.isEmpty()) name = "download";
        StringBuilder encoded = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (c < 128 && (Character.isLetterOrDigit(c) || "!#$&+-.^_`|~".indexOf(c) >= 0)) encoded.append(c);
            else encoded.append('%').append(String.format("%02X", (int) c));
        }
        return "attachment; filename=\"" + name.replaceAll("[^A-Za-z0-9 ._()-]", "_") + "\"; filename*=UTF-8''" + encoded;
    }
}
