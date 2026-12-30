package com.github.nikipo.ussoi.media.stream;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraInfo;
import com.github.nikipo.ussoi.media.camera.Cameras;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import ussoi.v1.Camera;
import ussoi.v1.CameraTile;
import ussoi.v1.CameraView;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.VideoConfig;
import ussoi.v1.VideoSize;

/**
 * Keeps the cameras of a joined picture running: those in the view and no others. One that leaves the view while it
 * records stays connected to the picture, because each change of its outputs costs its file some frames. Changes of
 * the view are carried out one after the other, in the order of the calls. A camera that is missing or fails gets a
 * message in its tile, and the others go on. {@link StreamService} makes one for each joined stream. Without Android
 * code, so tests can use it. Not safe for threads: all calls and callbacks are on the media thread.
 */
final class ViewCameras {
    /** A camera with a lower rate is used only if it has no size with this one. */
    private static final int SMOOTH_FPS = 30;
    /**
     * Android also calls a camera free when this app could not open it. A report within this time after a failure is
     * ignored, or a broken camera would be tried without end.
     */
    static final long OWN_REPORT_MS = 1_000;

    /** Carries out the decisions. Tests put a fake here. */
    interface Work {
        /** Makes an output that draws this camera into its tile. */
        Output output(VideoConfig video);

        /** See {@link Cameras#attach(com.github.nikipo.ussoi.media.camera.CameraEngine.Role, List, String, Cameras.Results)}. */
        void attach(List<Output> outputs, Cameras.Results results);

        /** @param done runs when none of these cameras writes to its surface any more */
        void detach(List<String> cameraIds, Runnable done);

        /** Changes the picture, which keeps its size. */
        void draw(List<CameraTile> tiles, PictureLayout.Heat heat);

        /** Frees the surface of a camera that is detached. {@code message} stays in its tile, {@code null} for none. */
        void closeTile(String cameraId, String message);

        /** {@link #view}, or the heat, is new. */
        void onChanged();

        /** A camera of the view does not run although it is connected. The stream goes on. */
        void onCameraFailed(Error error);
    }

    private final CameraInfo cameras;
    private final Supplier<Collection<String>> recording;
    private final VideoConfig picture;
    private final Work work;
    private final LongSupplier clockMs;
    /** When the last try to run a camera failed, by id. */
    private final Map<String, Long> failedAtMs = new HashMap<>();
    private final ArrayDeque<Runnable> waiting = new ArrayDeque<>();
    /** A change is being carried out, so the next one waits in {@link #waiting}. */
    private boolean changing;
    private boolean closed;
    /** The outputs of the cameras that run, or that are being attached. */
    private final Map<String, Output> running = new LinkedHashMap<>();
    private CameraView view = CameraView.getDefaultInstance();
    private PictureLayout.Heat heat = PictureLayout.Heat.NORMAL;

    /**
     * @param recording gives the cameras that record now, which never close for a view
     * @param picture size and rate of the whole picture; its camera is not used
     * @param clockMs a clock that never goes back
     */
    ViewCameras(CameraInfo cameras, Supplier<Collection<String>> recording, VideoConfig picture, Work work,
                LongSupplier clockMs) {
        this.cameras = cameras;
        this.recording = recording;
        this.picture = picture;
        this.work = work;
        this.clockMs = clockMs;
    }

    /** What the picture shows now. Without cameras until the first {@link #show} is done. */
    CameraView view() {
        return view;
    }

    /**
     * Shows other cameras or another layout. Cameras that are not in the view are closed, unless they record.
     *
     * @param wanted a checked view
     * @param reply  an error if not a single camera of it runs although one is connected. The view is then as before
     */
    void show(CameraView wanted, Completion reply) {
        enqueue(() -> arrange(wanted, error -> {
            CameraView before = view;
            if (error == null) {
                view = wanted;
                work.onChanged();
            }
            reply.done(error); // before going back, because the server waits only 10 s
            if (error == null || closed || before.getCameraIdsCount() == 0) nextChange();
            else arrange(before, ignored -> nextChange());
        }));
    }

    /** Cameras were plugged in or out, or recordings ended: starts what can run now, and renews the messages. */
    void refresh() {
        enqueue(() -> {
            if (closed) nextChange();
            else arrange(view, ignored -> nextChange());
        });
    }

    /** Recordings began. Only renews the messages: trying a broken camera again would hold up the recording. */
    void renewMessages() {
        enqueue(() -> {
            if (!closed) showMessages(view);
            nextChange();
        });
    }

    /** Nobody uses this camera any more. If it failed in the view, for example because another app took it, it runs again. */
    void onCameraFree(String cameraId) {
        Long failed = failedAtMs.get(cameraId);
        if (failed != null && clockMs.getAsLong() - failed < OWN_REPORT_MS) return;
        if (view.getCameraIdsList().contains(cameraId) && !running.containsKey(cameraId)) refresh();
    }

    /** The hotter the phone, the fewer pictures the tiles get. */
    void setHeat(PictureLayout.Heat heat) {
        if (heat == this.heat) return;
        this.heat = heat;
        if (view.getCameraIdsCount() == 0) return;
        work.draw(tiles(view), heat);
        work.onChanged();
    }

    /** The camera of this output stopped by itself. Ignored for an output that is no longer in use. */
    void onFault(Output output, Error error) {
        String id = output.cameraId();
        if (closed || running.get(id) != output) return;
        running.remove(id);
        boolean shown = view.getCameraIdsList().contains(id);
        work.closeTile(id, shown ? message(id) : null);
        if (shown && cameras.isConnected(id)) work.onCameraFailed(named(id, error, view));
    }

    /** What this camera gives to the picture, or {@code null} if it does not run for it. */
    VideoConfig videoOf(String cameraId) {
        return running.containsKey(cameraId) ? cameraVideo(cameras.find(cameraId), picture) : null;
    }

    /** The stream ends. No camera is attached any more; the caller detaches them. Waiting changes get their answer. */
    void close() {
        closed = true;
        running.clear();
    }

    /**
     * Chooses how a camera runs. The size depends only on the whole picture, so that a new layout never disturbs a
     * camera or its recording.
     *
     * @return the smallest size that covers the picture, else the largest one. {@code null} if the camera has none
     */
    static VideoConfig cameraVideo(Camera camera, VideoConfig picture) {
        int bestFps = 0;
        for (VideoSize size : camera.getSizesList()) bestFps = Math.max(bestFps, rate(size, picture.getFps()));
        VideoSize best = null;
        for (VideoSize size : camera.getSizesList()) {
            if (rate(size, picture.getFps()) < Math.min(bestFps, SMOOTH_FPS)) continue;
            if (best == null || isBetter(size, best, picture)) best = size;
        }
        return best == null ? null : VideoConfig.newBuilder().setCameraId(camera.getCameraId())
                .setWidth(best.getWidth()).setHeight(best.getHeight()).setFps(rate(best, picture.getFps())).build();
    }

    private static boolean isBetter(VideoSize size, VideoSize best, VideoConfig picture) {
        if (isExact(size, picture) || isExact(best, picture)) return isExact(size, picture);
        boolean covers = covers(size, picture);
        if (covers != covers(best, picture)) return covers;
        int difference = size.getWidth() * size.getHeight() - best.getWidth() * best.getHeight();
        return covers ? difference < 0 : difference > 0;
    }

    private static boolean isExact(VideoSize size, VideoConfig picture) {
        return size.getWidth() == picture.getWidth() && size.getHeight() == picture.getHeight();
    }

    private static boolean covers(VideoSize size, VideoConfig picture) {
        return size.getWidth() >= picture.getWidth() && size.getHeight() >= picture.getHeight();
    }

    /** The highest rate up to the wanted one, else the lowest one. */
    private static int rate(VideoSize size, int wanted) {
        int below = 0;
        int lowest = Integer.MAX_VALUE;
        for (int fps : size.getFpsList()) {
            if (fps <= wanted) below = Math.max(below, fps);
            lowest = Math.min(lowest, fps);
        }
        return below > 0 ? below : lowest;
    }

    private void enqueue(Runnable change) {
        waiting.add(change);
        if (!changing) nextChange();
    }

    /** Every change must end here once, or all later ones wait forever. */
    private void nextChange() {
        Runnable next = waiting.poll();
        changing = next != null;
        if (next != null) next.run();
    }

    /**
     * Closes the cameras that leave, opens the new ones, and then changes the picture. So a camera that leaves makes
     * room first, and its last picture stays until the new one is there.
     *
     * @param done gets an error if no camera runs although one was tried, or if the stream has ended
     */
    private void arrange(CameraView wanted, Completion done) {
        if (closed) {
            done.done(stopped());
            return;
        }
        List<String> leaving = new ArrayList<>(running.keySet());
        leaving.removeAll(wanted.getCameraIdsList());
        leaving.removeAll(recording.get());
        running.keySet().removeAll(leaving);
        if (leaving.isEmpty()) join(wanted, leaving, done);
        else work.detach(leaving, () -> join(wanted, leaving, done));
    }

    private void join(CameraView wanted, List<String> leaving, Completion done) {
        List<Output> joining = new ArrayList<>();
        if (!closed) {
            for (String id : wanted.getCameraIdsList()) {
                VideoConfig video = running.containsKey(id) || !cameras.isConnected(id) || isBlocked(id) ? null
                        : cameraVideo(cameras.find(id), picture);
                if (video == null) continue;
                Output output = work.output(video);
                running.put(id, output);
                joining.add(output);
            }
        }
        if (joining.isEmpty()) joined(wanted, leaving, Collections.emptyMap(), done);
        else work.attach(joining, failures -> joined(wanted, leaving, failures, done));
    }

    private void joined(CameraView wanted, List<String> leaving, Map<String, Error> failures, Completion done) {
        if (closed) {
            done.done(stopped());
            return;
        }
        running.keySet().removeAll(failures.keySet());
        for (String id : failures.keySet()) failedAtMs.put(id, clockMs.getAsLong());
        work.draw(tiles(wanted), heat);
        for (String id : leaving) work.closeTile(id, null);
        showMessages(wanted);
        if (!failures.isEmpty() && Collections.disjoint(running.keySet(), wanted.getCameraIdsList())) {
            done.done(failures.values().iterator().next());
            return;
        }
        for (Map.Entry<String, Error> failure : failures.entrySet()) {
            String id = failure.getKey();
            if (cameras.isConnected(id)) work.onCameraFailed(named(id, failure.getValue(), wanted));
        }
        done.done(null);
    }

    private List<CameraTile> tiles(CameraView of) {
        return PictureLayout.tilesFor(of, picture.getWidth(), picture.getHeight());
    }

    private void showMessages(CameraView of) {
        for (String id : of.getCameraIdsList()) if (!running.containsKey(id)) work.closeTile(id, message(id));
    }

    /** Says which camera is meant, if the view has several. */
    private Error named(String cameraId, Error error, CameraView of) {
        return of.getCameraIdsCount() < 2 ? error
                : error.toBuilder().setMessage(cameras.label(cameraId) + ": " + error.getMessage()).build();
    }

    /** Why a camera of the view does not run, in the few words that fit into a small tile. */
    private String message(String cameraId) {
        if (!cameras.isConnected(cameraId)) return "Not connected";
        return isBlocked(cameraId) ? "Not available while recording" : "Camera failed";
    }

    /** Whether the camera cannot run beside those that record. */
    private boolean isBlocked(String cameraId) {
        List<String> together = new ArrayList<>(recording.get());
        together.add(cameraId);
        return !cameras.mayRunTogether(together);
    }

    private static Error stopped() {
        return MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream was stopped.");
    }
}
