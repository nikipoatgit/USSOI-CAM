package com.github.nikipo.ussoi.media.stream;

import android.opengl.EGL14;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaLog;

import org.webrtc.EglBase;
import org.webrtc.GlRectDrawer;
import org.webrtc.VideoFrame;
import org.webrtc.VideoFrameDrawer;
import org.webrtc.VideoSink;

/**
 * Draws relayed frames into an encoder's input surface. Used and released on the relay's GL thread.
 * {@link H264UdpPath} creates it when the camera can no longer write into the encoder directly.
 */
final class EncoderSink implements VideoSink {
    private final EglBase.Context sharedContext;
    private final Surface target;
    private final Runnable onFailure;
    private EglBase egl;
    private GlRectDrawer shader;
    private VideoFrameDrawer drawer;
    private boolean failed;

    /**
     * Creates no GL objects yet: they are made with the first frame, on the GL thread.
     * @param sharedContext the context that owns the textures of the frames
     * @param target the encoder's input surface; the encoder releases it
     * @param onFailure runs once, on the GL thread, if drawing fails. Later frames are ignored
     */
    EncoderSink(EglBase.Context sharedContext, Surface target, Runnable onFailure) {
        this.sharedContext = sharedContext;
        this.target = target;
        this.onFailure = onFailure;
    }

    @Override
    public void onFrame(VideoFrame frame) {
        if (failed) return;
        withOwnContext(() -> {
            try {
                if (egl == null) open();
                egl.makeCurrent();
                drawer.drawFrame(frame, shader, null, 0, 0, egl.surfaceWidth(), egl.surfaceHeight());
                egl.swapBuffers(frame.getTimestampNs());
            } catch (RuntimeException e) {
                failed = true;
                MediaLog.e("encoder", "", "Cannot draw into the encoder", e);
                onFailure.run();
            }
        });
    }

    /** Frees the GL objects. Must run on the relay's GL thread, after the last frame. */
    void release() {
        if (egl == null) return;
        withOwnContext(() -> {
            try {
                if (egl.hasSurface()) egl.makeCurrent();
                drawer.release();
                shader.release();
            } catch (RuntimeException e) {
                // The encoder is released first, and some graphics drivers refuse a surface without its owner.
                MediaLog.w("encoder", "", "Cannot free the drawing objects", e);
            } finally {
                egl.release();
            }
        });
        egl = null;
    }

    private void open() {
        egl = EglBase.create(sharedContext, EglBase.CONFIG_RECORDABLE);
        shader = new GlRectDrawer();
        drawer = new VideoFrameDrawer();
        egl.createSurface(target);
    }

    /**
     * Runs work that changes the current GL context, and puts the old one back.
     * The texture helper on this thread needs its own context current for the next camera frame.
     */
    private static void withOwnContext(Runnable work) {
        EGLDisplay display = EGL14.eglGetCurrentDisplay();
        EGLSurface draw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW);
        EGLSurface read = EGL14.eglGetCurrentSurface(EGL14.EGL_READ);
        EGLContext context = EGL14.eglGetCurrentContext();
        try {
            work.run();
        } finally {
            EGL14.eglMakeCurrent(display, draw, read, context);
        }
    }
}
