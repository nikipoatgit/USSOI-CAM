package com.github.nikipo.ussoi.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.SystemClock;
import android.view.Surface;

import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Role;
import com.github.nikipo.ussoi.media.camera.CameraPlan;
import com.github.nikipo.ussoi.media.camera.Cameras;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

import ussoi.v1.Camera;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;
import ussoi.v1.VideoSize;

/**
 * Takes single pictures for an AI agent, also while the camera streams or records. The camera runs for about a second
 * before, so that brightness and focus are right. One at a time. {@link DefaultMediaController} owns it and calls it on
 * the media thread.
 */
final class PictureTaker {
    private static final int LONG_SIDE = 1920;
    private static final int FPS = 30;
    /** Time from the first frame to the one that is kept. */
    private static final long SETTLE_MS = 800;
    /** For everything. The server waits 10 s, and the connection for the picture needs some of it. */
    private static final long LIMIT_MS = 6_000;

    /** Takes the picture, or the reason why there is none. */
    interface Result {
        /** @param jpeg {@code null} if there is an error */
        void done(byte[] jpeg, Error error);
    }

    private final Context context;
    private final Handler media;
    private final CameraCatalog catalog;
    private final Cameras cameras;
    /** The one that is being taken, or {@code null}. */
    private Shot current;

    PictureTaker(Context context, Handler media, CameraCatalog catalog, Cameras cameras) {
        this.context = context;
        this.media = media;
        this.catalog = catalog;
        this.cameras = cameras;
    }

    /** @param longSide the most pixels of the longer side */
    void take(String requestId, String cameraId, int longSide, Result result) {
        try {
            MediaPermissions.require(context, false);
            if (current != null) throw new MediaException(ErrorCode.ERROR_CODE_BUSY, "Another picture is being taken. Try again.");
            new Shot(requestId, video(cameraId), longSide, result).start();
        } catch (MediaException e) {
            result.done(null, e.toProto());
        }
    }

    /** The camera of this output has ended. Other outputs are ignored. */
    void onCameraFault(Output output, Error error) {
        if (current != null && current.output == output) current.finish(null, error);
    }

    /** Ends the picture that is being taken, because everything stops. */
    void cancel() {
        if (current != null) {
            current.finish(null, MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The phone's service is shutting down."));
        }
    }

    /** The largest usual size of the camera. Its rate counts only if nothing else uses the camera. */
    private VideoConfig video(String cameraId) throws MediaException {
        for (Camera camera : catalog.cameras()) {
            if (!camera.getCameraId().equals(cameraId)) continue;
            VideoSize best = null;
            for (VideoSize size : camera.getSizesList()) {
                if (size.getFpsCount() == 0 || Math.max(size.getWidth(), size.getHeight()) > LONG_SIDE) continue;
                if (best == null || size.getWidth() * size.getHeight() > best.getWidth() * best.getHeight()) best = size;
            }
            if (best == null) break;
            int fps = best.getFps(0);
            for (int each : best.getFpsList()) if (Math.abs(each - FPS) < Math.abs(fps - FPS)) fps = each;
            return VideoConfig.newBuilder().setCameraId(cameraId).setWidth(best.getWidth()).setHeight(best.getHeight())
                    .setFps(fps).build();
        }
        throw new MediaException(ErrorCode.ERROR_CODE_CAMERA_ERROR, "This camera is not connected.");
    }

    /** One picture. */
    private final class Shot {
        final String requestId;
        final VideoConfig video;
        final int longSide;
        final Result result;
        final ImageReader reader;
        final Output output;
        final Runnable timeout = () -> finish(null, MediaException.error(ErrorCode.ERROR_CODE_TIMEOUT, "The camera gave no picture in time."));
        private long firstFrameAt;
        private boolean over;

        Shot(String requestId, VideoConfig video, int longSide, Result result) {
            this.requestId = requestId;
            this.video = video;
            this.longSide = longSide;
            this.result = result;
            reader = ImageReader.newInstance(video.getWidth(), video.getHeight(), ImageFormat.YUV_420_888, 2);
            output = new Output(video, false) {
                @Override
                protected Surface surface(CameraPlan plan, boolean direct) {
                    return reader.getSurface();
                }
            };
        }

        void start() {
            current = this;
            media.postDelayed(timeout, LIMIT_MS);
            reader.setOnImageAvailableListener(source -> onImage(), media);
            cameras.attach(Role.PICTURE, output, requestId, error -> {
                if (error != null) finish(null, error);
            });
        }

        private void onImage() {
            if (over) return;
            try (Image image = reader.acquireLatestImage()) {
                if (image == null) return;
                long now = SystemClock.elapsedRealtime();
                if (firstFrameAt == 0) firstFrameAt = now;
                if (now - firstFrameAt < SETTLE_MS) return;
                finish(nv21(image), null);
            } catch (RuntimeException e) {
                MediaLog.w("picture", requestId, "Cannot read the picture", e);
                finish(null, MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, "The picture could not be read."));
            }
        }

        /** Lets go of the camera and gives the answer. Only the first call counts. */
        void finish(byte[] nv21, Error error) {
            if (over) return;
            over = true;
            media.removeCallbacks(timeout);
            // The next picture waits until the camera no longer writes into the reader.
            cameras.detach(Role.PICTURE, video.getCameraId(), requestId, () -> {
                reader.close();
                current = null;
            });
            if (error != null) {
                result.done(null, error);
                return;
            }
            int degrees = catalog.sensorOrientation(video.getCameraId());
            // Not on the media thread, which must go on with the stream.
            new Thread(() -> {
                byte[] jpeg = null;
                try {
                    jpeg = jpeg(nv21, video.getWidth(), video.getHeight(), degrees, longSide);
                } catch (RuntimeException | OutOfMemoryError e) {
                    MediaLog.w("picture", requestId, "Cannot make the JPEG: " + e, null);
                }
                result.done(jpeg, jpeg != null ? null
                        : MediaException.error(ErrorCode.ERROR_CODE_INTERNAL, "The picture could not be made."));
            }, "picture").start();
        }
    }

    /** Copies the picture, because the image must be closed soon. First the brightness, then V and U in turn. */
    private static byte[] nv21(Image image) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] out = new byte[width * height * 3 / 2];
        Image.Plane[] planes = image.getPlanes();
        copy(planes[0], width, height, out, 0, 1);
        copy(planes[2], width / 2, height / 2, out, width * height, 2);
        copy(planes[1], width / 2, height / 2, out, width * height + 1, 2);
        return out;
    }

    private static void copy(Image.Plane plane, int width, int height, byte[] out, int at, int step) {
        ByteBuffer from = plane.getBuffer();
        for (int y = 0; y < height; y++) {
            int row = y * plane.getRowStride();
            for (int x = 0; x < width; x++, at += step) out[at] = from.get(row + x * plane.getPixelStride());
        }
    }

    private static byte[] jpeg(byte[] nv21, int width, int height, int degrees, int longSide) {
        ByteArrayOutputStream whole = new ByteArrayOutputStream();
        new YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(new Rect(0, 0, width, height), 95, whole);
        Bitmap bitmap = BitmapFactory.decodeByteArray(whole.toByteArray(), 0, whole.size());
        return Pictures.upright(bitmap, degrees, longSide);
    }
}
