package com.github.nikipo.ussoi.media.stream;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.MediaPermissions;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;
import com.github.nikipo.ussoi.media.camera.Cameras;

import org.webrtc.DataChannel;
import org.webrtc.PeerConnection;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import ussoi.v1.CameraTile;
import ussoi.v1.CameraView;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StreamMode;
import ussoi.v1.StreamState;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;
import ussoi.v1.ViewLayout;

/**
 * Carries out stream requests: the state machine decides, this class builds and drives the parts.
 * There is one stream at a time. It is direct, from one camera, or joined from the cameras of a view, see
 * {@link StreamRules}. For a joined one {@link ViewCameras} keeps the cameras running.
 * The media controller creates one and calls it on the media thread only. The listener is called there too.
 */
public final class StreamService {

    /** What the stream reports. Called on the media thread. */
    public interface Listener {
        /** Something about the stream changed. The state is a complete snapshot. */
        void onStreamState(StreamState state);

        /** An SDP answer or ICE candidate for the browser that owns the stream. */
        void onLocalSignal(String peerId, Signal signal);

        /**
         * The stream ended with an error. The state with the same error was sent before.
         * @param requestId the request that started the stream
         */
        void onStreamFailed(Error error, String requestId);

        /** A camera of the view does not run. Its tile says so, and the stream goes on. */
        void onCameraFailed(Error error, String requestId);
    }

    private static final String COMPONENT = "stream";
    /** Encoders do not follow lower targets, so on a weaker link the video pauses instead. */
    private static final int MIN_LINK_BITRATE_LIMIT_BPS = 150_000;
    /** The video share, in percent, that sets no limit. */
    private static final int FULL_SHARE = 100;

    private final Context context;
    private final Handler media;
    private final CameraCatalog catalog;
    private final Cameras cameras;
    private final RtcRuntime rtc;
    private final Supplier<Map<String, VideoConfig>> recordings;
    private final StreamRules rules;
    private final Listener listener;
    private final StreamFsm fsm;

    /** The parts of the open stream, or {@code null}. The path outlives the peer while the camera detaches. */
    private VideoPath path;
    private PeerSession peer;
    /** The cameras of a joined stream, or {@code null}. */
    private ViewCameras viewCameras;
    /** What the camera of a direct stream writes to, or {@code null}. */
    private CameraEngine.Output directOutput;
    /** The camera of a direct stream is changing. Updates are refused until it is done. */
    private boolean switchingCamera;

    /** What the current or last stream uses. Set on STARTING, and kept for the snapshot of a failed stream. */
    private String requestId = "";
    private StreamMode mode = StreamMode.STREAM_MODE_UNSPECIFIED;
    /** The wanted video. A limit for a weak link does not change its bitrate. */
    private VideoConfig video = VideoConfig.getDefaultInstance();
    /** What the picture shows. For a direct stream its only camera. */
    private CameraView view = CameraView.getDefaultInstance();
    private boolean audio;
    private boolean audioMuted;
    private boolean paused;
    private int rotation;
    /** Percent of the wanted bitrate that the link leaves for video. 0 pauses the video. */
    private int videoShare = FULL_SHARE;
    private PictureLayout.Heat heat = PictureLayout.Heat.NORMAL;

    /**
     * @param media the media thread, on which every method must be called
     * @param recordings gives what is being recorded, by camera id
     */
    public StreamService(Context context, Handler media, CameraCatalog catalog, Cameras cameras,
                         RtcRuntime rtc, Supplier<Map<String, VideoConfig>> recordings, Listener listener) {
        this.context = context;
        this.media = media;
        this.catalog = catalog;
        this.cameras = cameras;
        this.rtc = rtc;
        this.recordings = recordings;
        rules = new StreamRules(catalog, recordings);
        this.listener = listener;
        fsm = new StreamFsm(new Lifecycle(), new MediaTimer());
    }

    /**
     * Returns what the stream needs while this recording runs, for {@code CameraPlan}. {@code null} if the recording
     * may ignore the stream.
     * It is the video of the recording's camera. It is also that of another camera which this phone cannot run beside
     * it, if the stream is direct and would end without that camera.
     */
    public VideoConfig videoBeside(VideoConfig recording) {
        if (isIdle()) return null;
        String cameraId = recording.getCameraId();
        if (viewCameras != null) {
            VideoConfig shown = viewCameras.videoOf(cameraId);
            return shown == null ? null : CameraPlan.streamBeside(shown, recording, catalog);
        }
        boolean concerned = cameraId.equals(video.getCameraId())
                || !catalog.mayRunTogether(Arrays.asList(cameraId, video.getCameraId()));
        return concerned ? video : null;
    }

    /** Returns true when nothing is open: the stream is off or has failed. */
    public boolean isIdle() {
        return fsm.state() == StreamFsm.State.OFF || fsm.state() == StreamFsm.State.FAILED;
    }

    /**
     * Checks the command and starts the stream.
     * @param peerId the browser that will own the stream
     * @param iceServers for this stream only. They hold credentials: never log them
     * @param reply called when camera and encoder are ready, or with the reason for the refusal
     */
    public void start(String peerId, String requestId, StartStream command, List<IceServer> iceServers,
                      Completion reply) {
        StartStream checked;
        try {
            checked = rules.check(command);
            MediaPermissions.require(context, command.getAudio());
        } catch (MediaException e) {
            reply.done(e.toProto());
            return;
        }
        fsm.start(new StreamFsm.Start(peerId, requestId, checked, iceServers, reply));
    }

    /** Stops the stream if this browser owns it. Answered when everything is released. */
    public void stop(String peerId, String requestId, Completion reply) {
        fsm.stop(peerId, requestId, reply);
    }

    /**
     * Changes a running stream without a new negotiation. Fields that are not set stay as they are.
     * All fields are checked before the first one is applied. A new view or camera comes first, and the other fields
     * follow only if that worked. Views wait for the one before them.
     */
    public void update(String peerId, String requestId, UpdateStream wanted, Completion reply) {
        Error refusal = fsm.refusal(peerId);
        if (refusal != null) {
            reply.done(refusal);
            return;
        }
        if (switchingCamera) {
            reply.done(MediaException.error(ErrorCode.ERROR_CODE_BUSY,
                    "The camera is being changed. Try again in a moment."));
            return;
        }
        UpdateStream update;
        try {
            update = rules.check(wanted, running());
        } catch (MediaException e) {
            reply.done(e.toProto());
            return;
        }
        if (update.hasView()) {
            viewCameras.show(update.getView(), error -> {
                if (error == null) applyLive(update);
                reply.done(error);
            });
            return;
        }
        if (!update.hasCameraId() || update.getCameraId().equals(video.getCameraId())) {
            applyLive(update);
            reply.done(null);
            return;
        }
        switchCamera(requestId, update, reply);
    }

    /** Attaches the other camera to the same path. If that fails, the stream keeps its old settings. */
    private void switchCamera(String requestId, UpdateStream update, Completion reply) {
        VideoConfig wanted = video.toBuilder().setCameraId(update.getCameraId()).build();
        CameraEngine.Output output = path.cameraOutput(wanted);
        switchingCamera = true;
        cameras.switchStream(video.getCameraId(), output, requestId, error -> {
            switchingCamera = false;
            if (error == null && !fsm.isRunning()) {
                error = MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream was stopped.");
            }
            if (error == null) {
                directOutput = output;
                video = wanted;
                view = viewOf(wanted);
                applyLive(update);
            }
            reply.done(error);
        });
    }

    /** Passes a signal to the peer connection. Signals from anybody but the owner are ignored. */
    public void onSignal(String peerId, Signal signal) {
        if (!fsm.isRunning() || !fsm.current().peerId.equals(peerId)) {
            MediaLog.w(COMPONENT, "",
                    "ignored " + signal.getPayloadCase() + " that is not from the stream's owner", null);
            return;
        }
        peer.onSignal(signal);
    }

    /** Stops the stream if this browser owns it. */
    public void onPeerDisconnected(String peerId) {
        fsm.peerDisconnected(peerId);
    }

    /**
     * A camera no longer delivers its video. This ends a direct stream; a joined one goes on without it.
     * Ignored for an output that is no longer in use.
     */
    public void onCameraFault(CameraEngine.Output output, Error error) {
        if (viewCameras != null) viewCameras.onFault(output, error);
        else if (output == directOutput) fsm.fail(error);
    }

    /** Cameras were plugged in or out, or recordings ended. A joined picture then shows what is possible now. */
    public void refreshCameras() {
        if (viewCameras != null) viewCameras.refresh();
    }

    /** Recordings began. A joined picture then says which of its cameras cannot run beside them. */
    public void renewCameraMessages() {
        if (viewCameras != null) viewCameras.renewMessages();
    }

    /** Nobody uses this camera any more, so that a joined picture can have it back. */
    public void onCameraFree(String cameraId) {
        if (viewCameras != null) viewCameras.onCameraFree(cameraId);
    }

    /** On a hot phone a joined picture draws small tiles less often, and then the large ones. */
    void setHeat(PictureLayout.Heat heat) {
        this.heat = heat;
        if (viewCameras != null) viewCameras.setHeat(heat);
    }

    /**
     * Limits the video on a weak link. Ignored when no stream runs.
     * @param percent of the wanted bitrate that the link leaves for video; 0 pauses it
     */
    public void setVideoShare(int percent) {
        if (!fsm.isRunning() || path == null || percent == videoShare) return;
        MediaLog.i(COMPONENT, requestId, "weak link control: video share " + videoShare + " % -> " + percent + " %");
        videoShare = percent;
        applyLinkBitrateLimit();
        publish();
    }

    private void applyLinkBitrateLimit() {
        path.setBitrate(allowedBitrate());
        path.setPaused(paused || videoShare == 0);
    }

    /** Returns the bitrate for the encoder in bit/s: the wanted one, lowered by the video share. */
    private int allowedBitrate() {
        int wanted = video.getBitrateBps();
        long share = (long) wanted * videoShare / FULL_SHARE;
        return (int) Math.min(wanted, Math.max(MIN_LINK_BITRATE_LIMIT_BPS, share));
    }

    /** Stops the stream, whoever owns it. {@link #isIdle} is true once everything is released. */
    public void shutdown() {
        fsm.shutdown();
    }

    /** Applies all fields except the camera and the view, and publishes the new state. */
    private void applyLive(UpdateStream update) {
        if (update.hasBitrateBps()) {
            video = Bitrates.withStreamDefault(video.toBuilder().setBitrateBps(update.getBitrateBps()).build());
            path.setBitrate(allowedBitrate());
        }
        if (update.hasAudioMuted()) {
            audioMuted = update.getAudioMuted();
            path.setAudioMuted(audioMuted);
        }
        if (update.hasPaused()) {
            paused = update.getPaused();
            path.setPaused(paused || videoShare == 0);
        }
        if (update.hasRotationDegrees()) {
            rotation = update.getRotationDegrees();
            path.setRotation(rotation);
        }
        publish();
    }

    private void publish() {
        listener.onStreamState(snapshot());
    }

    /** Builds the complete state for the browsers. */
    private StreamState snapshot() {
        StreamState.Builder state = StreamState.newBuilder().setPhase(phase(fsm.state()));
        if (fsm.state() == StreamFsm.State.OFF) return state.build();
        state.setMode(mode).setVideo(video);
        if (fsm.error() != null) return state.setError(fsm.error()).build();
        state.setOwnerPeerId(fsm.current().peerId)
                .setAudioMuted(audioMuted).setPaused(paused).setRotationDegrees(rotation)
                .setLinkBitrateLimitBps(videoShare == FULL_SHARE ? 0 : allowedBitrate()).setPausedByLink(videoShare == 0);
        return catalog.multiCamera() == null ? state.build()
                : withView(state, view, viewCameras == null ? PictureLayout.Heat.NORMAL : heat);
    }

    /**
     * Adds what only pages for several cameras know.
     *
     * @param state has the video
     * @param heat  normal for a direct stream, which is never reduced
     */
    static StreamState withView(StreamState.Builder state, CameraView view, PictureLayout.Heat heat) {
        VideoConfig video = state.getVideo();
        List<CameraTile> tiles = PictureLayout.tilesFor(view, video.getWidth(), video.getHeight());
        return state.setView(view).addAllTiles(tiles)
                .setReducedByPhone(PictureLayout.isReduced(tiles, video.getFps(), heat)).build();
    }

    /** The running stream as a command, for {@link StreamRules}. */
    private StartStream running() {
        StartStream.Builder running = StartStream.newBuilder().setMode(mode).setAudio(audio).setVideo(video);
        if (viewCameras != null) running.setView(view);
        return running.build();
    }

    /** The view of a stream with one camera. */
    private static CameraView viewOf(VideoConfig video) {
        return CameraView.newBuilder().addCameraIds(video.getCameraId()).setLayout(ViewLayout.VIEW_LAYOUT_EQUAL).build();
    }

    private static StreamState.Phase phase(StreamFsm.State state) {
        switch (state) {
            case STARTING:
                return StreamState.Phase.PHASE_STARTING;
            case WAITING_FOR_PEER:
                return StreamState.Phase.PHASE_WAITING_FOR_PEER;
            case LIVE:
                return StreamState.Phase.PHASE_LIVE;
            case STOPPING:
                return StreamState.Phase.PHASE_STOPPING;
            case FAILED:
                return StreamState.Phase.PHASE_FAILED;
            default:
                return StreamState.Phase.PHASE_OFF;
        }
    }

    /** Builds and releases the parts of one stream when the state machine says so. */
    private final class Lifecycle implements StreamFsm.Actions {
        @Override
        public void open(StreamFsm.Start start) {
            boolean joined = StreamRules.isJoined(start.command);
            try {
                path = mode == StreamMode.STREAM_MODE_WEBRTC
                        ? new WebRtcPath(rtc, catalog, media, video, audio, joined, fsm::fail)
                        : new H264UdpPath(rtc, catalog, media, video, joined, fsm::fail);
                peer = new PeerSession(media, rtc, start.iceServers, start.requestId, new PeerEvents());
            } catch (MediaException e) {
                MediaLog.e(COMPONENT, start.requestId, "Cannot start the stream", e);
                fsm.fail(e.toProto());
                return;
            } catch (RuntimeException e) {
                MediaLog.e(COMPONENT, start.requestId, "Cannot start the stream", e);
                fsm.fail(MediaException.error(ErrorCode.ERROR_CODE_INTERNAL, "The phone could not set up the stream."));
                return;
            }
            Completion opened = error -> {
                if (error == null) fsm.opened();
                else fsm.fail(error);
            };
            if (joined) {
                viewCameras = new ViewCameras(catalog, () -> recordings.get().keySet(), video,
                        new Picture(path.picture()), SystemClock::elapsedRealtime);
                viewCameras.setHeat(heat);
                viewCameras.show(view, opened);
            } else {
                directOutput = path.cameraOutput(video);
                cameras.attach(CameraEngine.Role.STREAM, directOutput, start.requestId, opened);
            }
        }

        @Override
        public void close() {
            if (path != null) path.disconnect();
            if (peer != null) peer.close();
            peer = null;
            if (viewCameras != null) viewCameras.close();
            viewCameras = null;
            directOutput = null;
            cameras.detachAll(CameraEngine.Role.STREAM, fsm.current().requestId, () -> {
                if (path != null) path.release();
                path = null;
                fsm.closed();
            });
        }

        @Override
        public void onStateChanged() {
            if (fsm.state() == StreamFsm.State.STARTING) {
                StartStream command = fsm.current().command;
                requestId = fsm.current().requestId;
                mode = command.getMode();
                video = command.getVideo();
                view = command.hasView() ? command.getView() : viewOf(video);
                audio = command.getAudio();
                audioMuted = false;
                paused = false;
                rotation = 0;
                videoShare = FULL_SHARE;
            }
            publish();
            if (fsm.state() == StreamFsm.State.FAILED) listener.onStreamFailed(fsm.error(), requestId);
        }
    }

    /** Connects the cameras of a view with the picture that joins them. */
    private final class Picture implements ViewCameras.Work {
        private final PictureComposer composer;

        Picture(PictureComposer composer) {
            this.composer = composer;
        }

        @Override
        public CameraEngine.Output output(VideoConfig video) {
            return composer.output(video);
        }

        @Override
        public void attach(List<CameraEngine.Output> outputs, Cameras.Results results) {
            cameras.attach(CameraEngine.Role.STREAM, outputs, requestId, results);
        }

        @Override
        public void detach(List<String> cameraIds, Runnable done) {
            int last = cameraIds.size() - 1; // they are carried out in this order
            for (int i = 0; i <= last; i++) {
                cameras.detach(CameraEngine.Role.STREAM, cameraIds.get(i), requestId, i == last ? done : () -> { });
            }
        }

        @Override
        public void draw(List<CameraTile> tiles, PictureLayout.Heat heat) {
            composer.show(tiles, heat);
        }

        @Override
        public void closeTile(String cameraId, String message) {
            composer.closeCamera(cameraId, message);
        }

        @Override
        public void onChanged() {
            view = viewCameras.view();
            video = video.toBuilder().setCameraId(view.getCameraIds(0)).build();
            publish();
        }

        @Override
        public void onCameraFailed(Error error) {
            listener.onCameraFailed(error, requestId);
        }
    }

    /** Passes events of the peer connection to the video path or the state machine. */
    private final class PeerEvents implements PeerSession.Listener {
        @Override
        public void onOfferApplied(PeerConnection connection) {
            path.onOfferApplied(connection);
        }

        @Override
        public void onAnswerApplied() {
            path.onAnswerApplied();
        }

        @Override
        public void onDataChannel(DataChannel channel) {
            path.onDataChannel(channel);
        }

        @Override
        public void onLocalSignal(Signal signal) {
            listener.onLocalSignal(fsm.current().peerId, signal);
        }

        @Override
        public void onConnected() {
            fsm.connected();
        }

        @Override
        public void onDisconnected() {
            fsm.disconnected();
        }

        @Override
        public void onFailed() {
            fsm.connectionFailed();
        }

        @Override
        public void onNegotiationError(Error error) {
            fsm.fail(error);
        }
    }

    /** The timer of the state machine, on the media thread. */
    private final class MediaTimer implements StreamFsm.Timer {
        private Runnable pending;

        @Override
        public void start(long delayMs, Runnable task) {
            cancel();
            pending = task;
            media.postDelayed(task, delayMs);
        }

        @Override
        public void cancel() {
            if (pending != null) media.removeCallbacks(pending);
            pending = null;
        }
    }
}
