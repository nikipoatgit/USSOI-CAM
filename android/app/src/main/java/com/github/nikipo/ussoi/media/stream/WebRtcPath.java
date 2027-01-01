package com.github.nikipo.ussoi.media.stream;

import android.os.Handler;
import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpCapabilities;
import org.webrtc.RtpParameters;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import ussoi.v1.Error;
import ussoi.v1.VideoConfig;

/**
 * WEBRTC mode: media tracks with the library's own encoder and congestion control.
 * Frames come from one camera through a {@link FrameRelay}, or from several through a {@link PictureComposer}. This is
 * the only mode with sound and rotation, and with a change of camera in a direct stream.
 */
final class WebRtcPath implements VideoPath {
    private static final List<String> STREAM_ID = Collections.singletonList("ussoi");
    /**
     * Limit for the first bitrate, in bit/s. Starting there skips the library's slow ramp-up from 300 kbit/s without
     * flooding a mobile uplink.
     */
    private static final int MAX_START_BITRATE = 1_500_000;

    private final PeerConnectionFactory factory;
    /** One of the two is {@code null}. */
    private final FrameRelay relay;
    private final PictureComposer picture;
    private final VideoSource videoSource;
    private final VideoTrack videoTrack;
    private final AudioSource audioSource;
    private final AudioTrack audioTrack;
    private final int fps;
    /** The connection and its video sender, from the first offer to {@link #disconnect}, otherwise {@code null}. */
    private PeerConnection connection;
    private RtpSender videoSender;
    private int bitrateBps;
    private boolean paused;
    private boolean audioMuted;
    private boolean released;

    /**
     * Creates the tracks. They are added to the connection when the offer is applied.
     * @param video what to send; the bitrate must be set
     * @param audio whether to send sound from the microphone
     * @param joined whether the picture is joined from several cameras
     * @param onError gets a failure of the joined picture, on the media thread
     * @throws MediaException if the phone's graphics system does not start
     */
    WebRtcPath(RtcRuntime rtc, CameraCatalog catalog, Handler media, VideoConfig video, boolean audio, boolean joined,
               Consumer<Error> onError) throws MediaException {
        factory = rtc.factory();
        fps = video.getFps();
        bitrateBps = video.getBitrateBps();
        VideoSource source = factory.createVideoSource(false);
        try {
            VideoSink sink = source.getCapturerObserver()::onFrameCaptured;
            relay = joined ? null : new FrameRelay(catalog, rtc.egl(), video, sink);
            picture = !joined ? null : new PictureComposer(catalog, rtc.egl(), video, sink, () -> media.post(() -> {
                if (!released) onError.accept(PictureComposer.FAILURE);
            }));
        } catch (MediaException e) {
            source.dispose();
            throw e;
        }
        videoSource = source;
        videoSource.getCapturerObserver().onCapturerStarted(true);
        videoTrack = factory.createVideoTrack("video", videoSource);
        audioSource = audio ? factory.createAudioSource(new MediaConstraints()) : null;
        audioTrack = audio ? factory.createAudioTrack("audio", audioSource) : null;
    }

    @Override
    public PictureComposer picture() {
        return picture;
    }

    @Override
    public CameraEngine.Output cameraOutput(VideoConfig video) {
        return new CameraEngine.Output(video, false) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) {
                return relay.surfaceFor(plan);
            }
        };
    }

    @Override
    public void onOfferApplied(PeerConnection connection) {
        if (videoSender != null) return; // a renegotiation keeps the tracks
        this.connection = connection;
        videoSender = connection.addTrack(videoTrack, STREAM_ID);
        if (audioTrack != null) connection.addTrack(audioTrack, STREAM_ID);
        preferH264();
    }

    @Override
    public void onAnswerApplied() {
        connection.setBitrate(null, Math.min(bitrateBps, MAX_START_BITRATE), null);
        applySenderLimits();
    }

    @Override
    public void setBitrate(int bitrateBps) {
        this.bitrateBps = bitrateBps;
        applySenderLimits();
    }

    @Override
    public void setPaused(boolean paused) {
        this.paused = paused;
        applySenderLimits();
        applyAudio();
    }

    @Override
    public void setAudioMuted(boolean muted) {
        audioMuted = muted;
        applyAudio();
    }

    @Override
    public void setRotation(int degrees) {
        if (picture != null) picture.setRotation(degrees);
        else relay.setRotation(degrees);
    }

    @Override
    public void disconnect() {
        connection = null;
        videoSender = null;
    }

    @Override
    public void release() {
        released = true;
        if (picture != null) picture.release(() -> { });
        else relay.release(() -> { });
        videoSource.getCapturerObserver().onCapturerStopped();
        videoTrack.dispose();
        videoSource.dispose();
        if (audioTrack != null) {
            audioTrack.dispose();
            audioSource.dispose();
        }
    }

    /** A pause also silences the sound. */
    private void applyAudio() {
        if (audioTrack != null) audioTrack.setEnabled(!audioMuted && !paused);
    }

    /** Gives the sender its bitrate, frame rate and pause. Does nothing before the offer is applied. */
    private void applySenderLimits() {
        if (videoSender == null) return;
        RtpParameters parameters = videoSender.getParameters();
        for (RtpParameters.Encoding encoding : parameters.encodings) {
            encoding.maxBitrateBps = bitrateBps;
            encoding.maxFramerate = fps;
            encoding.active = !paused;
        }
        videoSender.setParameters(parameters);
    }

    /**
     * Puts H.264 first in the answer. Phones encode H.264 in hardware; VP8 often falls back to the CPU. What is sent
     * follows the order of the offer, so the browser puts it first too.
     */
    private void preferH264() {
        List<RtpCapabilities.CodecCapability> codecs = factory
                .getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs;
        codecs.sort((a, b) -> Boolean.compare(isH264(b), isH264(a)));
        for (RtpTransceiver transceiver : connection.getTransceivers()) {
            if (transceiver.getSender().id().equals(videoSender.id())) transceiver.setCodecPreferences(codecs);
        }
    }

    private static boolean isH264(RtpCapabilities.CodecCapability codec) {
        return "video/H264".equalsIgnoreCase(codec.mimeType);
    }
}
