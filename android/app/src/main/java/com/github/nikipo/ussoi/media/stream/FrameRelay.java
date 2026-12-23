package com.github.nikipo.ussoi.media.stream;

import android.graphics.Matrix;
import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import org.webrtc.EglBase;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.TextureBufferImpl;
import org.webrtc.ThreadUtils;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * Takes camera frames through an off-screen texture and hands them on at the stream's size and rate,
 * upright as the sensor sees them. The sink runs on the relay's GL thread.
 */
final class FrameRelay {
    private final CameraCatalog catalog;
    private final SurfaceTextureHelper texture;
    private final Surface surface;
    private final VideoConfig video;
    private final FpsLimiter limiter;
    private final VideoSink sink;
    private volatile int rotation;
    private volatile Matrix sensorCorrection = new Matrix();

    FrameRelay(CameraCatalog catalog, EglBase.Context egl, VideoConfig video, VideoSink sink) throws MediaException {
        this.catalog = catalog;
        this.video = video;
        this.sink = sink;
        limiter = new FpsLimiter(video.getFps());
        texture = SurfaceTextureHelper.create("ussoi-gl", egl, true);
        if (texture == null) {
            throw new MediaException(ErrorCode.ERROR_CODE_INTERNAL, "The phone's graphics system could not start.");
        }
        surface = new Surface(texture.getSurfaceTexture());
        texture.startListening(this::onFrame);
    }

    /** Prepares the texture for the plan's camera and returns the surface the camera writes to. */
    Surface surfaceFor(CameraPlan plan) {
        Matrix correction = new Matrix();
        // The system turns texture frames to portrait and mirrors the front camera. Undo both.
        correction.preTranslate(0.5f, 0.5f);
        if (catalog.isFront(plan.cameraId)) correction.preScale(-1f, 1f);
        correction.preRotate(-catalog.sensorOrientation(plan.cameraId));
        correction.preTranslate(-0.5f, -0.5f);
        sensorCorrection = correction;
        texture.setTextureSize(plan.streamWidth, plan.streamHeight);
        texture.getSurfaceTexture().setDefaultBufferSize(plan.streamWidth, plan.streamHeight);
        return surface;
    }

    void setRotation(int degrees) {
        rotation = degrees;
    }

    /** @param onGlThread runs after the last frame, for sinks that own GL objects */
    void release(Runnable onGlThread) {
        texture.stopListening();
        ThreadUtils.invokeAtFrontUninterruptibly(texture.getHandler(), onGlThread);
        texture.dispose();
        surface.release();
    }

    private void onFrame(VideoFrame frame) {
        if (!limiter.accept(frame.getTimestampNs())) return;
        TextureBufferImpl raw = (TextureBufferImpl) frame.getBuffer();
        VideoFrame.Buffer upright = raw.applyTransformMatrix(sensorCorrection, raw.getWidth(), raw.getHeight());
        // Crop around the centre when the shapes differ, then scale.
        int cropWidth = Math.min(raw.getWidth(), raw.getHeight() * video.getWidth() / video.getHeight());
        int cropHeight = Math.min(raw.getHeight(), raw.getWidth() * video.getHeight() / video.getWidth());
        VideoFrame.Buffer scaled = upright.cropAndScale((raw.getWidth() - cropWidth) / 2,
                (raw.getHeight() - cropHeight) / 2, cropWidth, cropHeight, video.getWidth(), video.getHeight());
        upright.release();
        VideoFrame out = new VideoFrame(scaled, rotation, frame.getTimestampNs());
        sink.onFrame(out);
        out.release();
    }
}
