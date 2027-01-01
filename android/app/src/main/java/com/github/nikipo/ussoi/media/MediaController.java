package com.github.nikipo.ussoi.media;

import java.util.List;

import ussoi.v1.Error;
import ussoi.v1.Camera;
import ussoi.v1.CameraList;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.CameraSettings;
import ussoi.v1.DeviceEvent;
import ussoi.v1.IceServer;
import ussoi.v1.MultiCamera;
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

        /**
         * The recordings changed. Both are complete snapshots, not a difference.
         * @param sum all recordings as one
         * @param cameras one for each camera. Empty on a phone that never has several cameras
         */
        void onRecordingState(RecordingState sum, List<CameraRecordingState> cameras);

        /**
         * The cameras were read for the first time, or one was plugged in or out. Not called on a phone that never has
         * several cameras.
         * @param cameras also those that are gone
         * @param limits what the phone can do with them, as {@link #multiCamera}
         */
        void onCameraList(CameraList cameras, MultiCamera limits);

        /**
         * Light or zoom of a camera changed, also because it closed.
         * @param settings a complete snapshot: each camera that is zoomed or has its light on
         */
        void onCameraSettings(List<CameraSettings> settings);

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

    /** Takes the result of {@link #takePicture}. */
    interface PictureReply {
        /** @param jpeg {@code null} if there is an error */
        void send(byte[] jpeg, Error error);
    }

    /**
     * Takes one picture, also beside a stream or a recording. It never closes a camera for it.
     *
     * @param longSide the most pixels of the longer side
     */
    void takePicture(String requestId, String cameraId, int longSide, PictureReply reply);

    /** Returns the connected cameras with the sizes and frame rates they support. */
    List<Camera> cameras();

    /** Returns what this phone can do with several cameras, or {@code null} if it uses one only. */
    MultiCamera multiCamera();

    /**
     * Starts a stream, or takes it over from another owner if the command says so.
     * The answer comes when the camera and encoder are ready, before the browser is connected.
     * @param requestId goes into the log, to find everything that belongs to the request
     * @param peerId the browser that will own the stream
     * @param iceServers for this stream only. They hold credentials: never log them
     */
    void startStream(String requestId, String peerId, StartStream command, List<IceServer> iceServers, Reply reply);

    /**
     * Handles stop/update stream, start/stop recording, also of several cameras, and light and zoom. Any other command is answered with {@code UNSUPPORTED}.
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

    /** Stops everything and finalises all recordings, then runs {@code done} on the control thread. */
    void shutdown(Runnable done);
}
