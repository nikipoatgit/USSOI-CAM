package com.github.nikipo.ussoi.media.stream;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCodecInfo.EncoderCapabilities;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.camera.AvcCodecs;

import java.io.IOException;
import java.nio.ByteBuffer;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/** H.264 surface encoder tuned for low delay. */
final class AvcEncoder {
    /** Called on the encoder's thread. */
    interface Output {
        void onFrame(byte[] annexB, boolean keyframe, long presentationUs);

        void onEncoderError(String message);
    }

    private static final String COMPONENT = "encoder";
    private static final int KEYFRAME_INTERVAL_S = 2;

    private final Output output;
    private final HandlerThread thread = new HandlerThread("ussoi-encoder");
    private volatile MediaCodec codec;
    private Surface inputSurface;
    private volatile boolean released;
    private byte[] parameterSets = new byte[0]; // encoder thread only

    AvcEncoder(VideoConfig video, Output output) throws MediaException {
        this.output = output;
        MediaCodecInfo info = AvcCodecs.find(video.getWidth(), video.getHeight(), video.getFps());
        if (info == null) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "This phone has no H.264 encoder for that size and frame rate.");
        }
        thread.start();
        try {
            try {
                open(info, tunedFormat(info, video));
            } catch (IllegalArgumentException | IllegalStateException e) {
                // Some encoders refuse optional keys instead of ignoring them.
                MediaLog.w(COMPONENT, "", "Encoder refused the tuned format, using the plain one", e);
                open(info, plainFormat(video));
            }
        } catch (IOException | RuntimeException e) {
            release();
            throw new MediaException(ErrorCode.ERROR_CODE_ENCODER, "The phone's video encoder could not start.", e);
        }
    }

    Surface inputSurface() {
        return inputSurface;
    }

    void setBitrate(int bitrateBps) {
        setParameter(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrateBps);
    }

    void requestKeyframe() {
        setParameter(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
    }

    void release() {
        released = true;
        releaseCodec();
        thread.quitSafely();
    }

    private void open(MediaCodecInfo info, MediaFormat format) throws IOException {
        releaseCodec();
        codec = MediaCodec.createByCodecName(info.getName());
        codec.setCallback(new Callback(), new Handler(thread.getLooper()));
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        inputSurface = codec.createInputSurface();
        codec.start();
    }

    private synchronized void releaseCodec() {
        if (codec != null) codec.release();
        codec = null;
        if (inputSurface != null) inputSurface.release();
        inputSurface = null;
    }

    /** The codec may be released on another thread meanwhile. */
    private synchronized void setParameter(String key, int value) {
        if (codec == null) return;
        Bundle parameters = new Bundle();
        parameters.putInt(key, value);
        try {
            codec.setParameters(parameters);
        } catch (IllegalStateException e) {
            MediaLog.w(COMPONENT, "", "Encoder did not accept " + key, e);
        }
    }

    private static MediaFormat plainFormat(VideoConfig video) {
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, video.getWidth(), video.getHeight());
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, video.getBitrateBps());
        format.setInteger(MediaFormat.KEY_FRAME_RATE, video.getFps());
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_INTERVAL_S);
        return format;
    }

    private static MediaFormat tunedFormat(MediaCodecInfo info, VideoConfig video) {
        MediaFormat format = plainFormat(video);
        // Baseline has no B-frames, so nothing is ever reordered or held back.
        int level = H264Level.lowestFor(video.getWidth(), video.getHeight(), video.getFps(), video.getBitrateBps());
        if (level != 0) {
            format.setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.AVCProfileBaseline);
            format.setInteger(MediaFormat.KEY_LEVEL, level);
        }
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        format.setInteger(MediaFormat.KEY_OPERATING_RATE, video.getFps());
        if (Build.VERSION.SDK_INT >= 26) format.setInteger(MediaFormat.KEY_LATENCY, 1);
        if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        EncoderCapabilities encoder = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                .getEncoderCapabilities();
        if (encoder.isBitrateModeSupported(EncoderCapabilities.BITRATE_MODE_CBR)) {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, EncoderCapabilities.BITRATE_MODE_CBR);
        }
        return format;
    }

    private final class Callback extends MediaCodec.Callback {
        @Override
        public void onInputBufferAvailable(@NonNull MediaCodec codec, int index) {
            // Input comes from the surface.
        }

        @Override
        public void onOutputBufferAvailable(@NonNull MediaCodec codec, int index,
                                            @NonNull MediaCodec.BufferInfo info) {
            if (released) return;
            try {
                ByteBuffer buffer = codec.getOutputBuffer(index);
                if (buffer != null && info.size > 0) {
                    byte[] bytes = new byte[info.size];
                    buffer.position(info.offset);
                    buffer.get(bytes);
                    deliver(bytes, info);
                }
                codec.releaseOutputBuffer(index, false);
            } catch (IllegalStateException e) {
                if (!released) output.onEncoderError("The video encoder stopped working.");
            }
        }

        private void deliver(byte[] bytes, MediaCodec.BufferInfo info) {
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                parameterSets = bytes;
                return;
            }
            boolean keyframe = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            output.onFrame(keyframe ? H264Headers.withParameterSets(parameterSets, bytes) : bytes,
                    keyframe, info.presentationTimeUs);
        }

        @Override
        public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
            ByteBuffer sps = format.getByteBuffer("csd-0");
            ByteBuffer pps = format.getByteBuffer("csd-1");
            if (sps == null || pps == null) return;
            ByteBuffer both = ByteBuffer.allocate(sps.remaining() + pps.remaining());
            both.put(sps.duplicate()).put(pps.duplicate());
            parameterSets = both.array();
        }

        @Override
        public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
            if (released) return;
            MediaLog.e(COMPONENT, "", "Encoder error", e);
            output.onEncoderError("The phone's video encoder failed.");
        }
    }
}
