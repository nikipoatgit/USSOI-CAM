package com.github.nikipo.ussoi.media;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.documentfile.provider.DocumentFile;

import com.github.nikipo.ussoi.control.Protocol;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import ussoi.v1.Camera;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Request;
import ussoi.v1.Signal;

/** Stand-in until the media package is merged. */
public final class DefaultMediaController implements MediaController {

    private final Handler control;

    public DefaultMediaController(Context context, Looper controlLooper, Supplier<DocumentFile> videos,
                                  Listener listener) {
        control = new Handler(controlLooper);
    }

    @Override
    public List<Camera> cameras() {
        return Collections.emptyList();
    }

    @Override
    public void setIceServers(List<IceServer> servers) {
    }

    @Override
    public void handle(String requestId, String peerId, Request request, Reply reply) {
        reply.send(Protocol.error(ErrorCode.ERROR_CODE_UNSUPPORTED, "Video is not part of this build."));
    }

    @Override
    public void onSignal(String peerId, Signal signal) {
    }

    @Override
    public void onPeerGone(String peerId) {
    }

    @Override
    public void shutdown(Runnable done) {
        control.post(done);
    }
}
