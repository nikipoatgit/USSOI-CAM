package com.github.nikipo.ussoi.media.stream;

import com.github.nikipo.ussoi.media.camera.CameraEngine;

import org.webrtc.DataChannel;
import org.webrtc.PeerConnection;

import ussoi.v1.VideoConfig;

/** How one stream mode gets frames from the camera to the peer connection. Media thread only. */
interface VideoPath {
    CameraEngine.Output cameraOutput(VideoConfig video);

    default void onOfferApplied(PeerConnection connection) {
    }

    default void onAnswerApplied() {
    }

    default void onDataChannel(DataChannel channel) {
    }

    void setBitrate(int bitrateBps);

    void setPaused(boolean paused);

    default void setAudioMuted(boolean muted) {
    }

    default void setRotation(int degrees) {
    }

    /** Lets go of the peer connection, which closes next. The camera may still deliver frames. */
    void disconnect();

    /** After the peer connection is closed and the camera is detached. */
    void release();
}
