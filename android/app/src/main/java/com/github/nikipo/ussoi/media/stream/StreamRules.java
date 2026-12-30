package com.github.nikipo.ussoi.media.stream;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraInfo;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import ussoi.v1.CameraView;
import ussoi.v1.ErrorCode;
import ussoi.v1.MultiCamera;
import ussoi.v1.StartStream;
import ussoi.v1.StreamMode;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.ViewLayout;

/**
 * Refuses stream requests that this phone or mode cannot do, before anything is opened or a running stream is taken
 * over. A stream is either joined, when the request has a view, or direct: one camera, as in version 3.0.0. High frame
 * rates are always direct. Without Android code, so tests can use it. {@link StreamService} asks it.
 */
final class StreamRules {
    /** libwebrtc encodes tracks at no more than this, and a joined picture is not drawn more often. */
    private static final int MAX_FPS = 60;

    private final CameraInfo cameras;
    private final Supplier<Map<String, VideoConfig>> recordings;

    /** @param recordings gives what is being recorded, by camera id */
    StreamRules(CameraInfo cameras, Supplier<Map<String, VideoConfig>> recordings) {
        this.cameras = cameras;
        this.recordings = recordings;
    }

    /** Whether the picture of this checked command is joined from the cameras of its view. */
    static boolean isJoined(StartStream command) {
        return command.hasView() && command.getVideo().getFps() <= MAX_FPS;
    }

    /** Returns the command with its bitrate, and with the camera of its view if it has one. */
    StartStream check(StartStream command) throws MediaException {
        boolean webRtc = command.getMode() == StreamMode.STREAM_MODE_WEBRTC;
        if (!webRtc && command.getMode() != StreamMode.STREAM_MODE_H264_UDP) {
            throw invalid("Choose a stream mode.");
        }
        if (command.getAudio() && !webRtc) throw unsupported("Sound works only in WebRTC mode.");
        VideoConfig video = Bitrates.withStreamDefault(command.getVideo());
        if (webRtc && video.getFps() > MAX_FPS) {
            throw unsupported("WebRTC mode sends at most " + MAX_FPS + " fps. Use H.264 over UDP for higher rates.");
        }
        Bitrates.requireValid(video.getBitrateBps());
        StartStream.Builder checked = command.toBuilder();
        if (command.hasView()) {
            CameraView view = check(command.getView());
            video = video.toBuilder().setCameraId(view.getCameraIds(0)).build();
            checked.setView(view);
        }
        StartStream result = checked.setVideo(video).build();
        if (isJoined(result)) {
            requirePicture(video);
        } else {
            if (result.getView().getCameraIdsCount() > 1) {
                throw unsupported(video.getFps() + " fps works only with one camera that offers it.");
            }
            requireDirect(video);
        }
        return result;
    }

    /**
     * Returns the update as it must be carried out: a joined stream gets a view instead of a camera, and a direct one
     * a camera instead of a view.
     *
     * @param running mode, sound and video of the stream now, and the view if it is joined
     */
    UpdateStream check(UpdateStream update, StartStream running) throws MediaException {
        if (update.hasBitrateBps()) Bitrates.requireValid(update.getBitrateBps());
        if (update.hasAudioMuted() && !running.getAudio()) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_STATE, "This stream has no sound.");
        }
        UpdateStream.Builder checked = update.toBuilder();
        String current = running.getVideo().getCameraId();
        if (update.hasView()) {
            checked.clearCameraId(); // the view goes before it
            CameraView view = check(update.getView());
            checked.setView(view);
            if (!isJoined(running)) {
                if (view.getCameraIdsCount() > 1) {
                    throw new MediaException(ErrorCode.ERROR_CODE_INVALID_STATE,
                            "This stream shows one camera only. Stop it and start it again to show several.");
                }
                checked.clearView();
                if (!view.getCameraIds(0).equals(current)) checked.setCameraId(view.getCameraIds(0));
            }
        }
        if (running.getMode() != StreamMode.STREAM_MODE_WEBRTC
                && (checked.hasCameraId() || checked.hasRotationDegrees())) {
            throw unsupported("In H.264 mode, stop the stream to change the camera. Rotation is not available.");
        }
        int degrees = update.getRotationDegrees();
        if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
            throw invalid("Rotation must be 0, 90, 180 or 270.");
        }
        if (checked.hasCameraId() && isJoined(running)) {
            CameraView one = running.getView().toBuilder().clearCameraIds().addCameraIds(checked.getCameraId()).build();
            checked.clearCameraId().setView(check(one));
        } else if (checked.hasCameraId()) {
            requireDirect(running.getVideo().toBuilder().setCameraId(checked.getCameraId()).build());
        }
        return checked.build();
    }

    /** Returns the view with a known layout. A disconnected camera is allowed. */
    private CameraView check(CameraView view) throws MediaException {
        List<String> ids = view.getCameraIdsList();
        MultiCamera limits = cameras.multiCamera();
        int max = limits == null ? 1 : limits.getMaxViewCameras();
        if (ids.isEmpty()) throw invalid("Choose at least one camera.");
        if (new HashSet<>(ids).size() < ids.size()) throw invalid("A camera can be shown only once.");
        for (String id : ids) if (cameras.find(id) == null) throw invalid("This phone does not have that camera.");
        if (ids.size() > max) {
            throw invalid(max == 1 ? "This phone shows only one camera at a time."
                    : "This phone shows at most " + max + " cameras at once.");
        }
        List<String> connected = new ArrayList<>(ids);
        connected.removeIf(id -> !cameras.isConnected(id));
        cameras.requireTogether(connected, recordings.get().keySet());
        boolean known = view.getLayout() == ViewLayout.VIEW_LAYOUT_ONE_LARGE
                || view.getLayout() == ViewLayout.VIEW_LAYOUT_SIDE_BY_SIDE;
        return known ? view : view.toBuilder().setLayout(ViewLayout.VIEW_LAYOUT_EQUAL).build();
    }

    /** The size of a joined picture need not be one of a camera, but the phone must be able to encode it. */
    private void requirePicture(VideoConfig video) throws MediaException {
        int width = video.getWidth();
        int height = video.getHeight();
        int fps = video.getFps();
        if (width <= 0 || height <= 0 || fps <= 0 || width % 2 != 0 || height % 2 != 0
                || !cameras.canEncode(width, height, fps)) {
            throw unsupported("This phone cannot send " + Integer.toUnsignedString(width) + "x"
                    + Integer.toUnsignedString(height) + " at " + Integer.toUnsignedString(fps) + " fps.");
        }
    }

    /** A direct stream needs a size and rate of its camera, and one that fits to a recording. */
    private void requireDirect(VideoConfig video) throws MediaException {
        CameraPlan.resolve(video, recordingBeside(video.getCameraId()), cameras);
    }

    /** What the camera records, or else a recording that needs the only camera this phone can open. */
    private VideoConfig recordingBeside(String cameraId) {
        Map<String, VideoConfig> all = recordings.get();
        if (all.containsKey(cameraId)) return all.get(cameraId);
        for (VideoConfig other : all.values()) {
            if (!cameras.mayRunTogether(Arrays.asList(cameraId, other.getCameraId()))) return other;
        }
        return null;
    }

    private static MediaException invalid(String message) {
        return new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, message);
    }

    private static MediaException unsupported(String message) {
        return new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED, message);
    }
}
