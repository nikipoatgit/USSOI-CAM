package com.github.nikipo.ussoi.media.stream;

import android.content.Context;
import android.os.Handler;

import com.github.nikipo.ussoi.media.Bitrates;
import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.media.MediaPermissions;
import com.github.nikipo.ussoi.media.camera.CameraCatalog;
import com.github.nikipo.ussoi.media.camera.CameraEngine;
import com.github.nikipo.ussoi.media.camera.CameraPlan;

import org.webrtc.DataChannel;
import org.webrtc.PeerConnection;

import java.util.List;
import java.util.function.Supplier;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.IceServer;
import ussoi.v1.Signal;
import ussoi.v1.StartStream;
import ussoi.v1.StreamMode;
import ussoi.v1.StreamState;
import ussoi.v1.UpdateStream;
import ussoi.v1.VideoConfig;

/**
 * Carries out stream requests: the state machine decides, this class builds and drives the parts.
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
    }

    private static final String COMPONENT = "stream";
    /** libwebrtc encodes tracks at no more than this. */
    private static final int WEBRTC_MAX_FPS = 60;
    /** Encoders do not follow lower targets, so on a weaker link the video pauses instead. */
    private static final int MIN_LINK_BITRATE_LIMIT_BPS = 150_000;
    /** The video share, in percent, that sets no limit. */
    private static final int FULL_SHARE = 100;

    private final Context context;
    private final Handler media;
    private final CameraCatalog catalog;
    private final CameraEngine camera;
    private final RtcRuntime rtc;
    private final Supplier<VideoConfig> recordingVideo;
    private final Listener listener;
    private final StreamFsm fsm;

    /** The parts of the open stream, or {@code null}. The path outlives the peer while the camera detaches. */
    private VideoPath path;
    private PeerSession peer;
    /** A camera change is running. Updates are refused until it is done. */
    private boolean switchingCamera;

    /** What the current or last stream uses. Set on STARTING, and kept for the snapshot of a failed stream. */
    private String requestId = "";
    private StreamMode mode = StreamMode.STREAM_MODE_UNSPECIFIED;
    /** The wanted video. A limit for a weak link does not change its bitrate. */
    private VideoConfig video = VideoConfig.getDefaultInstance();
    private boolean audio;
    private boolean audioMuted;
    private boolean paused;
    private int rotation;
    /** Percent of the wanted bitrate that the link leaves for video. 0 pauses the video. */
    private int videoShare = FULL_SHARE;

    /**
     * @param media the media thread, on which every method must be called
     * @param recordingVideo gives what is being recorded, or {@code null}
     */
    public StreamService(Context context, Handler media, CameraCatalog catalog, CameraEngine camera,
                         RtcRuntime rtc, Supplier<VideoConfig> recordingVideo, Listener listener) {
        this.context = context;
        this.media = media;
        this.catalog = catalog;
        this.camera = camera;
        this.rtc = rtc;
        this.recordingVideo = recordingVideo;
        this.listener = listener;
        fsm = new StreamFsm(new Lifecycle(), new MediaTimer());
    }

    /** Returns what the camera delivers for the stream, or {@code null} when there is none. */
    public VideoConfig activeVideo() {
        return isIdle() ? null : video;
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
        VideoConfig resolved = Bitrates.withStreamDefault(command.getVideo());
        try {
            validate(command, resolved);
        } catch (MediaException e) {
            reply.done(e.toProto());
            return;
        }
        fsm.start(new StreamFsm.Start(peerId, requestId, command.toBuilder().setVideo(resolved).build(),
                iceServers, reply));
    }

    /** Stops the stream if this browser owns it. Answered when everything is released. */
    public void stop(String peerId, String requestId, Completion reply) {
        fsm.stop(peerId, requestId, reply);
    }

    /**
     * Changes a running stream without a new negotiation. Fields that are not set stay as they are.
     * All fields are checked before the first one is applied. A new camera is opened first, and the other fields
     * follow only if that worked.
     */
    public void update(String peerId, String requestId, UpdateStream update, Completion reply) {
        Error refusal = fsm.refusal(peerId);
        if (refusal != null) {
            reply.done(refusal);
            return;
        }
        try {
            validate(update);
        } catch (MediaException e) {
            reply.done(e.toProto());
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
        VideoConfig wanted = withCamera(update.getCameraId());
        switchingCamera = true;
        camera.attach(CameraEngine.Role.STREAM, path.cameraOutput(wanted), requestId, error -> {
            switchingCamera = false;
            if (error == null && !fsm.isRunning()) {
                error = MediaException.error(ErrorCode.ERROR_CODE_INVALID_STATE, "The stream was stopped.");
            }
            if (error == null) {
                video = wanted;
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

    /** Ends the stream because the camera no longer delivers its video. */
    public void onCameraFault(Error error) {
        fsm.fail(error);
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

    /** Refuses what this phone or mode cannot do, before anything is opened or a running stream is taken over. */
    private void validate(StartStream command, VideoConfig resolved) throws MediaException {
        boolean webRtc = command.getMode() == StreamMode.STREAM_MODE_WEBRTC;
        if (!webRtc && command.getMode() != StreamMode.STREAM_MODE_H264_UDP) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "Choose a stream mode.");
        }
        if (command.getAudio() && !webRtc) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED, "Sound works only in WebRTC mode.");
        }
        if (webRtc && resolved.getFps() > WEBRTC_MAX_FPS) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "WebRTC mode sends at most " + WEBRTC_MAX_FPS + " fps. Use H.264 over UDP for higher rates.");
        }
        Bitrates.requireValid(resolved.getBitrateBps());
        MediaPermissions.require(context, command.getAudio());
        CameraPlan.resolve(resolved, recordingVideo.get(), catalog);
    }

    private void validate(UpdateStream update) throws MediaException {
        if (switchingCamera) {
            throw new MediaException(ErrorCode.ERROR_CODE_BUSY, "The camera is being changed. Try again in a moment.");
        }
        if (update.hasBitrateBps()) Bitrates.requireValid(update.getBitrateBps());
        if (update.hasAudioMuted() && !audio) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_STATE, "This stream has no sound.");
        }
        if (mode != StreamMode.STREAM_MODE_WEBRTC && (update.hasCameraId() || update.hasRotationDegrees())) {
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "In H.264 mode, stop the stream to change the camera. Rotation is not available.");
        }
        int degrees = update.getRotationDegrees();
        if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) {
            throw new MediaException(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "Rotation must be 0, 90, 180 or 270.");
        }
        if (update.hasCameraId()) {
            CameraPlan.resolve(withCamera(update.getCameraId()), recordingVideo.get(), catalog);
        }
    }

    private VideoConfig withCamera(String cameraId) {
        return video.toBuilder().setCameraId(cameraId).build();
    }

    /** Applies all fields except the camera, and publishes the new state. */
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
        return state.setOwnerPeerId(fsm.current().peerId)
                .setAudioMuted(audioMuted).setPaused(paused).setRotationDegrees(rotation)
                .setLinkBitrateLimitBps(videoShare == FULL_SHARE ? 0 : allowedBitrate()).setPausedByLink(videoShare == 0).build();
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
            try {
                path = mode == StreamMode.STREAM_MODE_WEBRTC
                        ? new WebRtcPath(rtc, catalog, video, audio)
                        : new H264UdpPath(rtc, catalog, media, video, fsm::fail);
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
            camera.attach(CameraEngine.Role.STREAM, path.cameraOutput(video), start.requestId, error -> {
                if (error == null) fsm.opened();
                else fsm.fail(error);
            });
        }

        @Override
        public void close() {
            if (path != null) path.disconnect();
            if (peer != null) peer.close();
            peer = null;
            camera.detach(CameraEngine.Role.STREAM, fsm.current().requestId, () -> {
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
