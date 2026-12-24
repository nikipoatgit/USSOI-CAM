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

    /** What the media side reports by itself. All calls arrive on the control thread. */
    interface Listener {
        /** The stream changed. The state is a complete snapshot, not a difference. */
        void onStreamState(StreamState state);

        /** The recording changed. The state is a complete snapshot, not a difference. */
        void onRecordingState(RecordingState state);

        /**
         * An SDP answer or ICE candidate that must reach a browser.
         * @param peerId the browser that owns the stream
         */
        void onSignal(String peerId, Signal signal);

        /** Something an operator should read, such as a failure or a saved recording. */
        void onEvent(DeviceEvent event);
    }

    /** Takes the answer to one request. */
    interface Reply {
        /** Called exactly once per request, when the work is done or has failed. */
        void send(Response response);
    }

    /** Returns the cameras of this phone with the sizes and frame rates they support. */
    List<Camera> cameras();

    /**
     * Starts a stream, or takes it over from another owner if the command says so.
     * The answer comes when the camera and encoder are ready, before the browser is connected.
     * @param requestId goes into the log, to find everything that belongs to the request
     * @param peerId the browser that will own the stream
     * @param iceServers for this stream only. They hold credentials: never log them
     */
    void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers, Reply reply);

    /**
     * Handles stop/update stream and start/stop recording. Any other command is answered with {@code UNSUPPORTED}.
     * @param peerId the browser that asks. Only the owner may change or stop a running stream
     */
    void handle(String requestId, String peerId, Request request, Reply reply);

    /**
     * Takes an SDP offer or ICE candidate from a browser. It is ignored unless that browser owns the running stream.
     */
    void onSignal(String peerId, Signal signal);

    /** A browser has left. This stops its stream, but never a recording. */
    void onPeerDisconnected(String peerId);

    /**
     * Sets how much of its bitrate the running stream may use on a weak link. Each new stream starts at 100.
     * @param percent from 0 to 100; 0 pauses the video
     */
    void setVideoShare(int percent);

    /** Stops everything and finalises any recording, then runs {@code done} on the control thread. */
    void shutdown(Runnable done);
}
