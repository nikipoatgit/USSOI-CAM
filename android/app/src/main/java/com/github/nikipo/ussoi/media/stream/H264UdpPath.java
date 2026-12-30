package com.github.nikipo.ussoi.media.stream;

import android.os.Handler;
import android.os.SystemClock;
import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import org.webrtc.DataChannel;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * H264_UDP mode: our own encoder, sent over the data channel the browser created. In a direct stream the camera writes
 * straight into the encoder until a recording needs it too; from then on frames come through a texture. A joined
 * picture is always drawn into the encoder.
 * Frames go from {@link AvcEncoder} on its own thread to {@link FrameSender} on the media thread.
 */
final class H264UdpPath implements VideoPath, AvcEncoder.Output {
    private static final String CHANNEL_LABEL = "video";
    /** The only message a browser sends on the channel: this one byte asks for a keyframe. */
    private static final byte KEYFRAME_REQUEST = 1;

    private final RtcRuntime rtc;
    private final CameraCatalog catalog;
    private final Handler media;
    /** Called on the media thread when the encoder fails. Not called after {@link #release}. */
    private final Consumer<Error> onError;
    /** Replaced once at most, on the camera thread, and only in a direct stream. */
    private volatile AvcEncoder encoder;
    /** How many encoded frames may wait for the media thread, about 100 ms of video and at least 4. */
    private final int maxFramesInFlight;
    private final AtomicInteger framesInFlight = new AtomicInteger();
    private final VideoConfig video;

    /** Written on the encoder's thread only: a frame was dropped since the last one that was queued. */
    private volatile boolean frameLost;

    /** {@code null} for a direct stream. */
    private final PictureComposer picture;
    // In a direct stream created on the camera thread. Released on the media thread after the camera is detached.
    private volatile FrameRelay relay;
    private volatile EncoderSink sink;

    /** The channel and its sender are {@code null} until the browser's channel arrives. Media thread only. */
    private DataChannel channel;
    private FrameSender sender;
    private volatile int bitrateBps;
    private boolean paused;
    private boolean released;

    /**
     * Starts the encoder at once.
     * @param video what to encode; the bitrate must be set
     * @param joined whether the picture is joined from several cameras
     * @param onError gets a failure of the encoder or the joined picture, on the media thread
     * @throws MediaException if the phone has no encoder for this video, or if it does not start
     */
    H264UdpPath(RtcRuntime rtc, CameraCatalog catalog, Handler media, VideoConfig video, boolean joined,
                Consumer<Error> onError) throws MediaException {
        this.rtc = rtc;
        this.catalog = catalog;
        this.media = media;
        this.video = video;
        this.onError = onError;
        bitrateBps = video.getBitrateBps();
        maxFramesInFlight = Math.max(4, video.getFps() / 10);
        rtc.egl(); // created here, so the camera thread only reads it
        encoder = new AvcEncoder(video, this);
        if (!joined) {
            picture = null;
            return;
        }
        sink = encoderSink();
        try {
            picture = new PictureComposer(catalog, rtc.egl(), video, sink, () -> onFailure(PictureComposer.FAILURE));
        } catch (MediaException e) {
            encoder.release();
            throw e;
        }
    }

    @Override
    public PictureComposer picture() {
        return picture;
    }

    @Override
    public CameraEngine.Output cameraOutput(VideoConfig video) {
        return new CameraEngine.Output(video, true) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) throws MediaException {
                return direct ? encoder.inputSurface() : relayFor(plan);
            }
        };
    }

    /** Returns the surface of the relay. The first call replaces the encoder and creates the relay. Camera thread. */
    private Surface relayFor(CameraPlan plan) throws MediaException {
        if (relay == null) {
            // Some encoders keep the pixel format of their first frame, so one that the camera has written to shows
            // drawn frames as lines. The old one goes first, because a phone may have few of them.
            encoder.release();
            encoder = new AvcEncoder(video.toBuilder().setBitrateBps(bitrateBps).build(), this);
            media.post(() -> encoder.setBitrate(bitrateBps)); // it may have changed meanwhile
            sink = encoderSink();
            relay = new FrameRelay(catalog, rtc.egl(), video, sink);
        }
        return relay.surfaceFor(plan);
    }

    private EncoderSink encoderSink() {
        return new EncoderSink(rtc.egl(), encoder.inputSurface(),
                () -> onEncoderError("The video could not be passed to the encoder."));
    }

    @Override
    public void onDataChannel(DataChannel opened) {
        if (channel != null || !CHANNEL_LABEL.equals(opened.label())) {
            MediaLog.w("stream", "", "ignored an unexpected data channel", null);
            opened.dispose();
            return;
        }
        channel = opened;
        sender = new FrameSender(new RtcChannel(opened), () -> encoder.requestKeyframe(),
                SystemClock::elapsedRealtime, bitrateBps);
        sender.setPaused(paused);
        FrameSender target = sender;
        opened.registerObserver(new DataChannel.Observer() {
            @Override
            public void onBufferedAmountChange(long previousAmount) {
            }

            @Override
            public void onStateChange() {
            }

            @Override
            public void onMessage(DataChannel.Buffer message) {
                if (message.data.remaining() != 1 || message.data.get() != KEYFRAME_REQUEST) return;
                media.post(() -> {
                    if (sender == target) target.requestKeyframe();
                });
            }
        });
    }

    /** Encoder thread. The channel belongs to the media thread, and a short bounded queue leads to it. */
    @Override
    public void onFrame(byte[] annexB, boolean keyframe, long presentationUs) {
        long captureMs = CaptureClock.epochMs(presentationUs * 1000, System.nanoTime(),
                SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis());
        if (framesInFlight.get() >= maxFramesInFlight) {
            frameLost = true;
            return;
        }
        boolean afterLoss = frameLost;
        frameLost = false;
        framesInFlight.incrementAndGet();
        media.post(() -> {
            framesInFlight.decrementAndGet();
            if (sender == null) return;
            if (afterLoss) sender.onFrameLost();
            sender.offer(annexB, keyframe, captureMs);
        });
    }

    @Override
    public void onEncoderError(String message) {
        onFailure(MediaException.error(ErrorCode.ERROR_CODE_ENCODER_ERROR, message));
    }

    private void onFailure(Error error) {
        media.post(() -> {
            if (!released) onError.accept(error);
        });
    }

    @Override
    public void setBitrate(int bitrateBps) {
        this.bitrateBps = bitrateBps;
        encoder.setBitrate(bitrateBps);
        if (sender != null) sender.setBitrate(bitrateBps);
    }

    @Override
    public void setPaused(boolean paused) {
        this.paused = paused;
        if (sender != null) sender.setPaused(paused);
    }

    @Override
    public void disconnect() {
        sender = null;
        if (channel == null) return;
        channel.unregisterObserver();
        channel.dispose();
        channel = null;
    }

    @Override
    public void release() {
        released = true;
        // First, because a dead encoder can block the GL thread until its input surface is gone.
        encoder.release();
        if (relay != null) relay.release(sink::release);
        if (picture != null) picture.release(sink::release);
    }

    /** The browser's data channel, as {@link FrameSender} sees it. */
    private static final class RtcChannel implements FrameSender.Channel {
        private final DataChannel channel;

        RtcChannel(DataChannel channel) {
            this.channel = channel;
        }

        @Override
        public boolean isOpen() {
            return channel.state() == DataChannel.State.OPEN;
        }

        @Override
        public long bufferedAmount() {
            return channel.bufferedAmount();
        }

        @Override
        public boolean send(ByteBuffer packet) {
            return channel.send(new DataChannel.Buffer(packet, true));
        }
    }
}
