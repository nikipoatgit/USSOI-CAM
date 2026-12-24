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
 * Takes camera frames through an off-screen texture and hands them on at the stream's size and rate, upright as the
 * sensor sees them. The sink runs on the relay's GL thread.
 * {@link WebRtcPath} always uses one. {@link H264UdpPath} needs it only when a recording shares the camera.
 */
final class FrameRelay {
    private final CameraCatalog catalog;
    private final SurfaceTextureHelper texture;
    private final Surface surface;
    private final VideoConfig video;
    private final FpsLimiter limiter;
    private final VideoSink sink;
    /** Clockwise degrees written into each frame: 0, 90, 180 or 270. The picture itself is not turned. */
    private volatile int rotation;
    /** Undoes what the system does to texture frames. Depends on the camera. */
    private volatile Matrix sensorCorrection = new Matrix();

    /**
     * Creates the texture and its GL thread.
     * @param egl the shared context of {@link RtcRuntime}
     * @param video size and frame rate of the frames to hand on
     * @param sink gets the frames. It must retain a frame to keep it after the call
     */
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

    /**
     * Prepares the texture for the plan's camera and returns the surface the camera writes to.
     * Call it again for another camera. The surface stays the same, and the relay owns it.
     */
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

    /**
     * Sets the rotation the receiver should show the video with.
     * @param degrees 0, 90, 180 or 270, clockwise
     */
    void setRotation(int degrees) {
        rotation = degrees;
    }

    /**
     * Stops the frames and frees the texture and surface. Waits for the GL thread.
     * @param onGlThread runs after the last frame, for sinks that own GL objects
     */
    void release(Runnable onGlThread) {
        texture.stopListening();
        ThreadUtils.invokeAtFrontUninterruptibly(texture.getHandler(), onGlThread);
        texture.dispose();
        surface.release();
    }

    /** Turns, crops and scales one frame and gives it to the sink. GL thread. */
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
