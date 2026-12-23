package com.github.nikipo.ussoi.media;

import java.util.List;

import ussoi.v1.Camera;
import ussoi.v1.DeviceEvent;
import ussoi.v1.IceServer;
import ussoi.v1.RecordingState;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StreamState;

/**
 * Everything the rest of the app may know about camera, streaming and recording.
 * All methods are called on the control thread, and all callbacks arrive on it.
 * No method blocks: slow work runs on the implementation's own threads.
 */
public interface MediaController {

    interface Listener {
        void onStreamState(StreamState state);

        void onRecordingState(RecordingState state);

        void onSignal(String peerId, Signal signal);

        void onEvent(DeviceEvent event);
    }

    interface Reply {
        /** Called exactly once per request, when the work is done or has failed. */
        void send(Response response);
    }

    List<Camera> cameras();

    /** @param iceServers for this stream only */
    void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers, Reply reply);

    /** Handles stop/update stream and start/stop recording. */
    void handle(String requestId, String peerId, Request request, Reply reply);

    void onSignal(String peerId, Signal signal);

    void onPeerGone(String peerId);

    /** How much of its bitrate the running stream may use on a weak link; 0 pauses the video. */
    void setVideoShare(int percent);

    /** Stops everything and finalises any recording, then runs {@code done} on the control thread. */
    void shutdown(Runnable done);
}
