package com.github.nikipo.ussoi.media.stream;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import org.webrtc.EglBase;
import org.webrtc.GlRectDrawer;
import org.webrtc.GlTextureFrameBuffer;
import org.webrtc.GlUtil;
import org.webrtc.RendererCommon;
import org.webrtc.TextureBufferImpl;
import org.webrtc.ThreadUtils;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.YuvConverter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import ussoi.v1.CameraTile;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * Joins the cameras of a view into one picture and hands it on at a steady rate, also when no camera delivers.
 * Size and rate stay for its whole life, so the encoder and the connection never notice a new view.
 * Each camera writes to its own surface. Its frame is copied at the size of its tile and given back at once; the copy
 * is drawn again until the next one comes. Everything is drawn on one GL thread, where the sink runs too.
 * The methods may be called on any other thread.
 */
final class PictureComposer {
    private static final String COMPONENT = "picture";
    /** Finished pictures that may exist at once: one being drawn, the others waiting in the encoder. */
    private static final int MAX_PICTURES = 3;
    private static final Matrix IDENTITY = new Matrix();
    /** A dead encoder can block the GL thread. The camera thread, which waits for it, must go on then. */
    private static final long GL_TIMEOUT_MS = 3_000;
    /** For the operator, when {@code onFailure} was called. */
    static final Error FAILURE = MediaException.error(ErrorCode.ERROR_CODE_INTERNAL, "The phone's graphics system failed.");
    private static final int MESSAGE_COLOR = 0xFFBDBDBD;

    private final CameraCatalog catalog;
    private final int width;
    private final int height;
    private final int fps;
    private final VideoSink sink;
    private final Runnable onFailure;
    private final HandlerThread thread = new HandlerThread("ussoi-picture");
    private final Handler handler;
    private final Runnable tick = this::onTick;
    /** Clockwise degrees written into each frame. The picture itself is not turned. */
    private volatile int rotation;

    // Everything below belongs to the GL thread.
    private final Map<String, Source> sources = new HashMap<>();
    private final List<GlTextureFrameBuffer> freePictures = new ArrayList<>();
    private List<CameraTile> tiles = Collections.emptyList();
    private int[] rates = {};
    private EglBase egl;
    private GlRectDrawer drawer;
    /** For encoders that cannot read a texture. */
    private YuvConverter yuvConverter;
    /** When the next picture is due, on the clock of {@code System.nanoTime()}. */
    private long nextNs;
    private boolean stopped;
    private boolean released;

    /** One camera, or the message in its place. GL thread only. */
    private final class Source {
        /** The last picture of the camera, or the message, about as large as its tile. */
        final GlTextureFrameBuffer picture = new GlTextureFrameBuffer(GLES20.GL_RGBA);
        boolean hasPicture;
        /** Shown instead of the camera, or {@code null}. */
        String message;
        /** What the camera writes to. {@code null} while it is closed. */
        SurfaceTexture texture;
        Surface surface;
        int textureId;
        int bufferWidth;
        int bufferHeight;
        Matrix correction;
        /** Its place in the picture and its rate, or {@code null} while it is not shown. */
        CameraTile tile;
        FpsLimiter limiter;

        void open(int width, int height, Matrix correction) {
            if (texture == null) {
                textureId = GlUtil.generateTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
                texture = new SurfaceTexture(textureId);
                surface = new Surface(texture);
                texture.setOnFrameAvailableListener(this::onCameraFrame, handler);
            }
            if (message != null) hasPicture = false;
            message = null;
            bufferWidth = width;
            bufferHeight = height;
            this.correction = correction;
            texture.setDefaultBufferSize(width, height);
        }

        void close() {
            if (texture == null) return;
            texture.setOnFrameAvailableListener(null);
            surface.release();
            texture.release();
            GLES20.glDeleteTextures(1, new int[]{textureId}, 0);
            texture = null;
        }

        /** Always takes the frame, so that the camera gets its buffer back, but copies it only when the tile is due. */
        void onCameraFrame(SurfaceTexture from) {
            if (from != texture || message != null || stopped) return; // it was closed or has failed meanwhile
            try {
                texture.updateTexImage();
                // Some external cameras do not stamp their frames.
                long timestampNs = texture.getTimestamp() == 0 ? System.nanoTime() : texture.getTimestamp();
                if (tile == null || !limiter.accept(timestampNs)) return;
                float[] transform = new float[16];
                texture.getTransformMatrix(transform);
                Matrix upright = RendererCommon.convertMatrixToAndroidGraphicsMatrix(transform);
                upright.preConcat(correction);
                CameraTile size = PictureLayout.fit(tile, bufferWidth, bufferHeight);
                picture.setSize(size.getWidth(), size.getHeight());
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, picture.getFrameBufferId());
                drawer.drawOes(textureId, RendererCommon.convertMatrixFromAndroidGraphicsMatrix(upright),
                        bufferWidth, bufferHeight, 0, 0, size.getWidth(), size.getHeight());
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                hasPicture = true;
            } catch (RuntimeException e) {
                MediaLog.w(COMPONENT, "", "Cannot read the picture of a camera", e);
                message = "Camera failed";
                if (tile != null) draw(this::drawMessage);
            }
        }

        /** Writes the message in the middle of a picture of the tile's size. */
        void drawMessage() {
            int w = tile.getWidth();
            int h = tile.getHeight();
            Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.BLACK);
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(1, -1, 0, h / 2f); // the first row of a texture is the lowest
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(MESSAGE_COLOR);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(h / 10f);
            float tooWide = paint.measureText(message) / (w * 0.9f);
            if (tooWide > 1) paint.setTextSize(paint.getTextSize() / tooWide);
            canvas.drawText(message, w / 2f, (h - paint.ascent() - paint.descent()) / 2, paint);
            picture.setSize(w, h);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, picture.getTextureId());
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            bitmap.recycle();
            hasPicture = true;
        }
    }

    /**
     * Starts the GL thread. The picture is black until {@link #show} is called.
     * @param egl the shared context of {@link RtcRuntime}
     * @param video size and frame rate of the whole picture; its camera is not used
     * @param sink gets the frames on the GL thread, stamped on the clock of {@code System.nanoTime()}. It must retain
     *     a frame to keep it after the call. While it keeps all of them, no new ones are drawn
     * @param onFailure runs once, on the GL thread, if drawing fails. No frames come after it
     */
    PictureComposer(CameraCatalog catalog, EglBase.Context egl, VideoConfig video, VideoSink sink, Runnable onFailure)
            throws MediaException {
        this.catalog = catalog;
        this.sink = sink;
        this.onFailure = onFailure;
        width = video.getWidth();
        height = video.getHeight();
        fps = video.getFps();
        thread.start();
        handler = new Handler(thread.getLooper());
        try {
            onGlThread(() -> {
                try {
                    start(egl);
                } catch (RuntimeException e) {
                    tearDown();
                    throw e;
                }
                return null;
            });
        } catch (MediaException e) {
            // Too slow, or it has ended already and takes no more work. It must not draw for a sink that is gone.
            handler.postAtFrontOfQueue(() -> {
                stopped = true;
                handler.removeCallbacks(tick);
                tearDown();
            });
            throw e;
        }
    }

    /** Makes an output that draws a camera into its tile. It takes any rate, so a recording is never refused for it. */
    CameraEngine.Output output(VideoConfig video) {
        return new CameraEngine.Output(video, false) {
            @Override
            protected Surface surface(CameraPlan plan, boolean direct) throws MediaException {
                return openCamera(plan.cameraId, plan.streamWidth, plan.streamHeight);
            }

            @Override
            protected VideoConfig videoBeside(VideoConfig recording) {
                return CameraPlan.streamBeside(video, recording, catalog);
            }
        };
    }

    /**
     * Returns the surface this camera writes to, and takes away its message. Its last picture stays until a new one
     * comes. Call it again for another size: the surface stays the same. The composer owns the surface.
     * Waits for the GL thread. Not allowed after {@link #release}.
     * @param cameraId a camera of the catalog
     * @param width size of the camera's buffers, which it must offer. The picture keeps this shape
     */
    private Surface openCamera(String cameraId, int width, int height) throws MediaException {
        Matrix correction = SensorCorrection.of(catalog, cameraId);
        return onGlThread(() -> {
            Source source = source(cameraId);
            source.open(width, height, correction);
            return source.surface;
        });
    }

    /**
     * Frees the surface of a camera. Call it when the camera no longer writes to it. Also allowed for a camera that was
     * never opened, to show a message in its place.
     * @param message a few words for its tile, such as "Not connected", until the camera is opened again.
     *     {@code null} leaves the tile black
     */
    void closeCamera(String cameraId, String message) {
        handler.post(() -> draw(() -> {
            if (stopped) return;
            Source source = source(cameraId);
            source.close();
            source.message = message;
            source.hasPicture = false;
            if (message == null) {
                source.picture.release();
                sources.remove(cameraId);
            } else if (source.tile != null) {
                source.drawMessage();
            }
        }));
    }

    /**
     * Changes what the picture shows, from the next one on. Cameras that are new in the view stay black until they are
     * opened and deliver. Open cameras without a tile stay open.
     * @param tiles from {@link PictureLayout#tilesFor}, with the size of this picture
     */
    void show(List<CameraTile> tiles, PictureLayout.Heat heat) {
        int[] rates = PictureLayout.ratesFor(tiles, fps, heat);
        handler.post(() -> draw(() -> {
            if (stopped) return;
            this.tiles = tiles;
            this.rates = rates;
            for (Map.Entry<String, Source> each : sources.entrySet()) place(each.getKey(), each.getValue());
        }));
    }

    /**
     * Sets the rotation the receiver should show the video with.
     * @param degrees 0, 90, 180 or 270, clockwise
     */
    void setRotation(int degrees) {
        rotation = degrees;
    }

    /**
     * Stops the frames and frees all surfaces. Waits for the GL thread, which ends when the last frame is given back.
     * Call it once, when no camera writes to a surface any more. If the sink draws into an encoder, release the
     * encoder first: a dead one can block the GL thread.
     * @param onGlThread runs after the last frame, for sinks that own GL objects
     */
    void release(Runnable onGlThread) {
        ThreadUtils.invokeAtFrontUninterruptibly(handler, () -> {
            stopped = true;
            released = true;
            handler.removeCallbacks(tick);
            onGlThread.run();
            for (Source source : sources.values()) {
                source.close();
                source.picture.release();
            }
            sources.clear();
            if (freePictures.size() == MAX_PICTURES) tearDown();
        });
    }

    private void start(EglBase.Context shared) {
        if (stopped) return; // nobody waits for it any more
        egl = EglBase.create(shared, EglBase.CONFIG_PIXEL_BUFFER);
        egl.createDummyPbufferSurface();
        egl.makeCurrent();
        drawer = new GlRectDrawer();
        yuvConverter = new YuvConverter();
        for (int i = 0; i < MAX_PICTURES; i++) freePictures.add(new GlTextureFrameBuffer(GLES20.GL_RGBA));
        nextNs = System.nanoTime();
        handler.post(tick);
    }

    /** Frees what is left and ends the thread. */
    private void tearDown() {
        for (GlTextureFrameBuffer picture : freePictures) picture.release();
        if (yuvConverter != null) yuvConverter.release();
        if (drawer != null) drawer.release();
        if (egl != null) egl.release();
        thread.quitSafely();
    }

    private Source source(String cameraId) {
        Source source = sources.get(cameraId);
        if (source == null) {
            source = new Source();
            sources.put(cameraId, source);
            place(cameraId, source);
        }
        return source;
    }

    /** Gives a camera its tile and rate from the current view. */
    private void place(String cameraId, Source source) {
        source.tile = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (!tiles.get(i).getCameraId().equals(cameraId)) continue;
            source.tile = tiles.get(i);
            source.limiter = new FpsLimiter(rates[i]);
            if (source.message != null) source.drawMessage();
        }
    }

    /** Draws one picture and plans the next. After a delay it goes on from now, without catching up. */
    private void onTick() {
        if (stopped) return;
        draw(this::drawPicture);
        long intervalNs = 1_000_000_000L / fps;
        nextNs = Math.max(nextNs + intervalNs, System.nanoTime());
        long delayMs = (nextNs - System.nanoTime() + 999_999) / 1_000_000;
        if (!stopped) handler.postAtTime(tick, SystemClock.uptimeMillis() + Math.max(0, delayMs));
    }

    private void drawPicture() {
        if (freePictures.isEmpty()) return; // the encoder is behind
        GlTextureFrameBuffer picture = freePictures.get(freePictures.size() - 1);
        picture.setSize(width, height);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, picture.getFrameBufferId());
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        float[] unchanged = RendererCommon.convertMatrixFromAndroidGraphicsMatrix(IDENTITY);
        for (CameraTile tile : tiles) {
            Source source = sources.get(tile.getCameraId());
            if (source == null || !source.hasPicture) continue;
            int w = source.picture.getWidth();
            int h = source.picture.getHeight();
            CameraTile place = PictureLayout.fit(tile, w, h);
            // GL counts from the lower edge.
            int y = height - place.getY() - place.getHeight();
            drawer.drawRgb(source.picture.getTextureId(), unchanged, w, h,
                    place.getX(), y, place.getWidth(), place.getHeight());
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GlUtil.checkNoGLES2Error("picture");
        // The encoder reads it in another GL context, where it could still be half drawn.
        GLES20.glFinish();

        freePictures.remove(picture);
        VideoFrame.Buffer buffer = new TextureBufferImpl(width, height, VideoFrame.TextureBuffer.Type.RGB,
                picture.getTextureId(), IDENTITY, handler, yuvConverter, () -> handler.post(() -> giveBack(picture)));
        VideoFrame frame = new VideoFrame(buffer, rotation, nextNs);
        try {
            sink.onFrame(frame);
        } finally {
            frame.release();
        }
    }

    /** The sink no longer needs a picture. */
    private void giveBack(GlTextureFrameBuffer picture) {
        freePictures.add(picture);
        if (released && freePictures.size() == MAX_PICTURES) tearDown();
    }

    /** Runs GL work whose errors end the picture, but not the app. */
    private void draw(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    private void fail(RuntimeException cause) {
        if (stopped) return;
        stopped = true;
        MediaLog.e(COMPONENT, "", "Cannot draw the picture", cause);
        onFailure.run();
    }

    /** Runs work on the GL thread and waits for its result. In turn, so that it cannot overtake a close before it. */
    private <T> T onGlThread(Callable<T> work) throws MediaException {
        FutureTask<T> task = new FutureTask<>(work);
        handler.post(task);
        try {
            return task.get(GL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (ExecutionException | InterruptedException | TimeoutException e) {
            throw new MediaException(FAILURE.getCode(), FAILURE.getMessage(), e);
        }
    }
}
