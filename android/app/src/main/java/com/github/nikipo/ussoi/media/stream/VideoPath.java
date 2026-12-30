package com.github.nikipo.ussoi.media.stream;

import com.github.nikipo.ussoi.media.camera.CameraEngine;

import org.webrtc.DataChannel;
import org.webrtc.PeerConnection;

import ussoi.v1.VideoConfig;

/**
 * How one stream mode gets frames from the cameras to the peer connection. Media thread only.
 * {@link StreamService} creates one for each stream. At the end it calls {@link #disconnect} and then
 * {@link #release}. The methods with an empty default are for events and settings that a mode may not have.
 */
interface VideoPath {
    /** The picture that joins several cameras, with an output for each. {@code null} for a direct stream. */
    PictureComposer picture();

    /**
     * For a direct stream: returns the output to attach to its camera. It asks for its surface on the camera thread.
     * @param video what the camera must deliver. Another camera needs a new output
     */
    CameraEngine.Output cameraOutput(VideoConfig video);

    /** The browser's offer is applied. Tracks must be added here, before the answer is made. */
    default void onOfferApplied(PeerConnection connection) {
    }

    /** The connection is negotiated, so senders accept their settings. */
    default void onAnswerApplied() {
    }

    /** The browser opened a data channel. The path owns it from here on. */
    default void onDataChannel(DataChannel channel) {
    }

    /** Sets the bitrate of the video in bit/s. Allowed at any time before {@link #release}. */
    void setBitrate(int bitrateBps);

    /** Stops or continues sending. The camera and the connection stay open. */
    void setPaused(boolean paused);

    default void setAudioMuted(boolean muted) {
    }

    /** @param degrees 0, 90, 180 or 270, clockwise */
    default void setRotation(int degrees) {
    }

    /** Lets go of the peer connection, which closes next. The camera may still deliver frames. */
    void disconnect();

    /** Frees the encoder and textures. Call it after the peer connection is closed and all cameras are detached. */
    void release();
}
