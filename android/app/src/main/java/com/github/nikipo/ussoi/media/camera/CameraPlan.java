package com.github.nikipo.ussoi.media.camera;

import com.github.nikipo.ussoi.media.MediaException;

import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;

/**
 * How one camera serves the stream, the recording, or both. The camera runs at the recording's rate
 * when there is one, and the stream drops frames down to its own. Immutable, and without Android code, so tests can
 * use it. {@link CameraEngine} carries it out; the services call {@link #resolve} to refuse a request early.
 */
public final class CameraPlan {

    /** Android sends the second output of a high-speed session only this many frames. */
    static final int HIGH_SPEED_STREAM_FPS = 30;

    /** What the cameras can do. {@link CameraCatalog} answers it in the app. */
    public interface Capabilities {
        /** Whether camera and encoder can do exactly this size and rate. False for an unknown camera. */
        boolean supports(String cameraId, int width, int height, int fps, boolean highSpeed);
    }

    public final String cameraId;
    /** The rate the camera runs at, in frames per second. The stream may send fewer. */
    public final int fps;
    /** The camera needs a constrained high-speed session, because a normal one cannot reach the rate. */
    public final boolean highSpeed;
    /** Both outputs are in use, so the stream must read the camera through a texture. */
    public final boolean shared;
    /** Size of the camera buffers the stream reads, which may differ from the size it sends. */
    public final int streamWidth;
    public final int streamHeight;

    private CameraPlan(VideoConfig lead, boolean highSpeed, boolean shared, int streamWidth, int streamHeight) {
        this.cameraId = lead.getCameraId();
        this.fps = lead.getFps();
        this.highSpeed = highSpeed;
        this.shared = shared;
        this.streamWidth = streamWidth;
        this.streamHeight = streamHeight;
    }

    /**
     * Finds the way to run the camera for the given outputs. Either argument may be {@code null}, but not both.
     * A normal session is preferred to a high-speed one.
     *
     * @param stream    size and rate the stream sends
     * @param recording size and rate of the file
     * @throws MediaException with a text for the operator, if the camera cannot do it or the two do not fit together
     */
    public static CameraPlan resolve(VideoConfig stream, VideoConfig recording, Capabilities caps)
            throws MediaException {
        if (stream != null && recording != null) {
            if (!stream.getCameraId().equals(recording.getCameraId())) {
                throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                        "Stream and recording must use the same camera. Pick the camera that is already in use.");
            }
            if (recording.getFps() < stream.getFps()) {
                throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT,
                        "The recording rate (" + recording.getFps() + " fps) must be at least the stream rate ("
                                + stream.getFps() + " fps).");
            }
        }
        VideoConfig lead = recording != null ? recording : stream;
        boolean highSpeed = !supports(caps, lead, lead.getFps(), false);
        if (highSpeed && !supports(caps, lead, lead.getFps(), true)) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "This camera cannot do " + lead.getWidth() + "x" + lead.getHeight()
                            + " at " + lead.getFps() + " fps.");
        }
        boolean shared = stream != null && recording != null;
        if (shared && highSpeed && stream.getFps() > HIGH_SPEED_STREAM_FPS) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "While the phone records at " + lead.getFps() + " fps, it can stream at most "
                            + HIGH_SPEED_STREAM_FPS + " fps. Lower the stream rate or the recording rate.");
        }
        // High-speed sessions want one size for all outputs. Otherwise scale only if the camera
        // cannot deliver the stream's size at the recording's rate.
        VideoConfig source = shared && (highSpeed || !supports(caps, stream, lead.getFps(), false)) ? lead
                : stream != null ? stream : lead;
        return new CameraPlan(lead, highSpeed, shared, source.getWidth(), source.getHeight());
    }

    /**
     * Lowers the rate of a stream to what the camera can give beside a recording. For streams that take any rate, so
     * that they never stand in the way of a recording.
     *
     * @param recording {@code null} without one
     */
    public static VideoConfig streamBeside(VideoConfig stream, VideoConfig recording, Capabilities caps) {
        if (recording == null) return stream;
        int limit = supports(caps, recording, recording.getFps(), false) ? recording.getFps()
                : Math.min(recording.getFps(), HIGH_SPEED_STREAM_FPS);
        return stream.toBuilder().setFps(Math.min(stream.getFps(), limit)).build();
    }

    private static boolean supports(Capabilities caps, VideoConfig v, int fps, boolean highSpeed) {
        return caps.supports(v.getCameraId(), v.getWidth(), v.getHeight(), fps, highSpeed);
    }
}
