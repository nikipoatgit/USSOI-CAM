package com.github.nikipo.ussoi.control;

import android.content.Context;
import android.os.SystemClock;

import com.github.nikipo.ussoi.BuildConfig;
import com.github.nikipo.ussoi.browse.BrowseManager;
import com.github.nikipo.ussoi.events.EventMonitor;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.media.DefaultMediaController;
import com.github.nikipo.ussoi.media.MediaController;
import com.github.nikipo.ussoi.network.NetworkWatcher;
import com.github.nikipo.ussoi.network.ServerSocket;
import com.github.nikipo.ussoi.shell.LowPrioritySocketFactory;
import com.github.nikipo.ussoi.shell.ShellManager;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;
import com.github.nikipo.ussoi.system.DeviceDetails;
import com.github.nikipo.ussoi.system.TelemetryReader;
import com.github.nikipo.ussoi.tunnel.TunnelManager;

import com.google.protobuf.InvalidProtocolBufferException;

import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.OkHttpClient;
import okio.ByteString;
import ussoi.v1.CameraList;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.CameraSettings;
import ussoi.v1.DeviceEvent;
import ussoi.v1.DeviceHello;
import ussoi.v1.DeviceState;
import ussoi.v1.Envelope;
import ussoi.v1.IceServer;
import ussoi.v1.IceServers;
import ussoi.v1.LinkProbe;
import ussoi.v1.MultiCamera;
import ussoi.v1.RecordingState;
import ussoi.v1.Response;
import ussoi.v1.Signal;
import ussoi.v1.StreamState;
import ussoi.v1.TunnelSignal;

/**
 * Everything that lives between one start and one stop of the service. All fields belong to the control thread;
 * only {@link #start}, {@link #stop}, {@link #permissionsChanged} and {@link #warn} may be called from elsewhere.
 * It joins the connection, media, tunnels, shell, browsing and telemetry, and holds the {@link DeviceState} that the
 * server gets as a full snapshot on every change. The service makes one for each run. It is used once.
 */
public final class Session {

    /** Tells the service what happens in the session. */
    public interface Listener {
        /** Called on the control thread. After STOPPED there are no more calls. */
        void onState(ConnectionFsm.State state, String reason);

        /** Called on the control thread at the start and on every change of stream, recordings, cameras or tunnels. */
        void onDeviceState(DeviceState state);
    }

    /** Time between two telemetry readings. */
    private static final long TELEMETRY_MS = 2_000;
    /** How long a stop may take before the session ends anyway. */
    private static final long RELEASE_LIMIT_MS = 8_000;
    /** Longer, because a recording whose file is not finished cannot be played. */
    private static final long RECORDING_RELEASE_LIMIT_MS = 30_000;

    /** Socket send buffer of a download, in bytes. */
    private static final int DOWNLOAD_SEND_BUFFER = 256 * 1024;

    private final Context context;
    private final SessionConfig config;
    private final Listener listener;
    private final ControlThread control = new ControlThread();
    /** For reads that may block, such as those for {@code get_device_info}. */
    private final ExecutorService slowReads = Executors.newSingleThreadExecutor(r -> new Thread(r, "device-info"));
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build();
    private final ConnectionFsm fsm;
    private final LoginClient login;
    private final MediaController media;
    private final TunnelManager tunnels;
    private final ShellManager shell;
    private final BrowseManager browse;
    private final TelemetryReader telemetry;
    private final EventMonitor events;
    private final NetworkWatcher network;
    private final RequestRouter router;
    private final Outbox outbox;
    private final LinkCongestionController congestion = new LinkCongestionController();

    /** The last snapshot. Change it only through {@link #updateState}. */
    private DeviceState state = DeviceState.newBuilder()
            .setStream(StreamState.newBuilder().setPhase(StreamState.Phase.PHASE_OFF))
            .setRecording(RecordingState.newBuilder().setPhase(RecordingState.Phase.PHASE_OFF))
            .build();
    /** The control socket of the current attempt. {@code null} while there is none. */
    private ServerSocket socket;
    /** Opens the ICE servers that come over this connection. {@code null} while there is none. */
    private SealedBox.Key iceKeyPair;
    /** What the last greeting said about several cameras. {@code null} if nothing. */
    private MultiCamera sentLimits;
    private Scheduler.Task retryTimer;
    private Scheduler.Task telemetryTimer;
    private Scheduler.Task linkTimer;
    /** The share of its bitrate that video may use, in percent, as last given to {@link #media}. */
    private int videoShare = 100;
    private boolean mediaReleased;
    /** Whether the first connection still has to open the tunnels of the last process. */
    private boolean reopenTunnels;
    private boolean tunnelsReleased;

    /**
     * Builds all parts but starts nothing. Every session needs {@link #start} and later {@link #stop}, which also ends
     * its threads.
     *
     * @param config        what this run uses; must not change
     * @param settings      only for what may change while running, such as the switches of the shell and the files
     * @param reopenTunnels open the tunnels that were open when Android ended the last process
     */
    public Session(Context context, SessionConfig config, Settings settings, boolean reopenTunnels, Listener listener) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.listener = listener;
        fsm = new ConnectionFsm(new Effects(), new Backoff(1_000, 30_000, Math::random));
        outbox = new Outbox(this::isOnline, bytes -> socket != null && socket.send(bytes),
                () -> socket == null ? 0 : socket.queuedBytes());
        login = new LoginClient(client, config);
        media = new DefaultMediaController(this.context, control.looper(),
                new StorageFolder(this.context, settings)::recording, new MediaEvents());
        telemetry = new TelemetryReader(this.context, control.looper(), slowReads);
        network = new NetworkWatcher(this.context, () -> control.post(this::onNetworkChanged));
        tunnels = new TunnelManager(this.context, control, client, config.server, fsm::token, config.tunnels, settings,
                this::openBox, new TunnelEvents());
        state = state.toBuilder().addAllTunnels(tunnels.states()).build();
        OkHttpClient lowPriorityClient = client.newBuilder().socketFactory(new LowPrioritySocketFactory()).build();
        shell = new ShellManager(this.context, control, settings::remoteShell,
                (id, events) -> new ServerSocket(lowPriorityClient, config.server.shellUrl(id), fsm.token(), events),
                this::onShellChanged);
        OkHttpClient downloadClient = client.newBuilder()
                .socketFactory(new LowPrioritySocketFactory(DOWNLOAD_SEND_BUFFER)).build();
        browse = new BrowseManager(this.context, settings, control, this::openBrowseKey, this::isLinkSlow,
                (id, events) -> new ServerSocket(lowPriorityClient, config.server.browseUrl(id), fsm.token(), events),
                (id, events) -> new ServerSocket(downloadClient, config.server.downloadUrl(id), fsm.token(), events),
                this::onBrowseChanged);
        events = new EventMonitor(this.context, settings, control.looper(), telemetry::readForEvents, new MonitorEvents());
        state = withEvents(state);
        router = new RequestRouter(media, tunnels, shell, browse, events, this::readInfo, this::openIceServers, outbox::send);
        this.reopenTunnels = reopenTunnels;
    }

    /** Starts telemetry and the first connection attempt. Returns at once. Call it once. */
    public void start() {
        control.post(() -> {
            listener.onDeviceState(state);
            network.start();
            telemetry.start();
            events.start();
            fsm.start();
        });
    }

    /** Asks for the end. Returns at once; the listener gets {@code STOPPED} when everything is released. */
    public void stop() {
        control.post(fsm::stop);
    }

    /** A permission was granted while running, so telemetry can read more. */
    public void permissionsChanged() {
        control.post(telemetry::start);
    }

    /** Tells the operator about a problem of the service itself. */
    public void warn(String message) {
        control.post(() -> report(Protocol.warning("service", "", message)));
    }

    private DeviceState withEvents(DeviceState old) {
        return old.toBuilder().setEventRules(events.rules()).setAlarm(events.alarm()).build();
    }

    private void onNetworkChanged() {
        fsm.networkChanged();
        tunnels.networkChanged();
    }

    private void onShellChanged() {
        updateState(state.toBuilder().setShellOpen(shell.isOpen()).build());
    }

    private void onBrowseChanged() {
        updateState(state.toBuilder().setBrowseSessionOpen(browse.isOpen()).build());
    }

    /**
     * Whether background traffic should give way. True without a control connection too, so that a download does not
     * stand in the way of the next one.
     */
    private boolean isLinkSlow() {
        return !isOnline() || congestion.isSlow(SystemClock.elapsedRealtime());
    }

    /** Reads the details of the phone on {@link #slowReads} and replies on the control thread. */
    private void readInfo(Consumer<Response> reply) {
        slowReads.execute(() -> {
            Response answer;
            try {
                answer = DeviceDetails.info(context);
            } catch (RuntimeException e) {
                // Phone makers' system services sometimes throw; that must not end the app.
                AppLog.e("session", "Device details cannot be read", e);
                answer = Protocol.internalError();
            }
            Response info = answer;
            control.post(() -> reply.accept(info));
        });
    }

    private boolean isOnline() {
        return fsm.state() == ConnectionFsm.State.ONLINE;
    }

    /** Handles one message of the server. Those of an older connection are dropped. */
    private void onEnvelope(int generation, ByteString bytes) {
        if (!isOnline() || !fsm.isCurrent(generation)) return;
        Envelope envelope;
        try {
            envelope = Envelope.parseFrom(bytes.toByteArray());
        } catch (InvalidProtocolBufferException e) {
            AppLog.w("session", "Unreadable message of " + bytes.size() + " bytes dropped");
            return;
        }
        switch (envelope.getBodyCase()) {
            case SERVER_HELLO:
                fsm.greeted(generation, envelope.getProtocolVersion());
                if (isOnline()) openTunnels(envelope.getServerHello().getSupportsUdpTunnels());
                break;
            case REQUEST:
                router.handle(envelope);
                break;
            case SIGNAL:
                media.onSignal(envelope.getPeerId(), envelope.getSignal());
                break;
            case TUNNEL_SIGNAL:
                tunnels.onSignal(envelope.getTunnelSignal());
                break;
            case PEER_DISCONNECTED:
                media.onPeerDisconnected(envelope.getPeerId());
                break;
            case LINK_PROBE:
                congestion.answered(envelope.getLinkProbe().getId(), SystemClock.elapsedRealtime());
                break;
            default:
                AppLog.w("session", "Unexpected message " + envelope.getBodyCase() + " dropped");
        }
    }

    /**
     * Decrypts the ICE servers of one stream. The exceptions may hold parts of the message, so they are not logged.
     *
     * @param requestId the {@code start_stream} request, for which alone the server sealed the list
     */
    private List<IceServer> openIceServers(String requestId, com.google.protobuf.ByteString sealed)
            throws GeneralSecurityException {
        return openBox("ice for phone " + requestId, sealed);
    }

    /** Decrypts ICE servers with the key of this connection. {@code purpose} is the one of proto/README.md. */
    private List<IceServer> openBox(String purpose, com.google.protobuf.ByteString sealed)
            throws GeneralSecurityException {
        if (iceKeyPair == null) throw new GeneralSecurityException("Not connected");
        try {
            return IceServers.parseFrom(iceKeyPair.open(purpose, sealed.toByteArray())).getServersList();
        } catch (InvalidProtocolBufferException e) {
            throw new GeneralSecurityException("The ICE servers cannot be read");
        }
    }

    /** Decrypts the key of one browse session with the key of this connection. */
    private byte[] openBrowseKey(String browseSessionId, com.google.protobuf.ByteString sealed) throws GeneralSecurityException {
        if (iceKeyPair == null) throw new GeneralSecurityException("Not connected");
        return iceKeyPair.open("browse for phone " + browseSessionId, sealed.toByteArray());
    }

    /**
     * Runs on every new connection: sends the greeting with a new key, the state, what was kept and a first reading,
     * then
     * starts the regular work. The greeting comes first.
     */
    private void greetServer() {
        iceKeyPair = new SealedBox.Key();
        sendHello();
        outbox.send(Envelope.newBuilder().setDeviceState(state));
        outbox.sendKept();
        // The first reading always goes out, although the greeting may still be in the queue.
        outbox.send(Envelope.newBuilder().setTelemetry(telemetry.read()));
        telemetryTimer = control.after(TELEMETRY_MS, this::sendTelemetry);
        congestion.connected();
        watchLink();
    }

    /** Says what this phone is and can do, with the key of this connection. Again when its limits for cameras change. */
    private void sendHello() {
        DeviceHello.Builder hello = DeviceHello.newBuilder()
                .setAppVersion(BuildConfig.VERSION_NAME)
                .setIdentity(DeviceDetails.identity(context))
                .addAllCameras(media.cameras())
                .setEncryptedBrowse(true)
                .setPictures(true)
                .setEventSupport(events.support())
                .setIcePublicKey(com.google.protobuf.ByteString.copyFrom(iceKeyPair.publicKey()));
        sentLimits = media.multiCamera();
        if (sentLimits != null) hello.setMultiCamera(sentLimits);
        outbox.send(Envelope.newBuilder().setDeviceHello(hello));
    }

    /** Runs after the greeting of the server, which says what kind of tunnels it can take. */
    private void openTunnels(boolean supportsUdp) {
        tunnels.serverReachable(supportsUdp);
        if (reopenTunnels) {
            // Not before, because their sockets need the token of the login.
            reopenTunnels = false;
            tunnels.reopen();
        }
    }

    /** Judges the link, adjusts video and the shell to it, sends the next probe and calls itself again. */
    private void watchLink() {
        long now = SystemClock.elapsedRealtime();
        int share = congestion.update(now, state.getStream().getPhase() == StreamState.Phase.PHASE_LIVE);
        if (share != videoShare) {
            AppLog.i("session", "Link delay " + congestion.delayMs(now) + " ms, video share " + share + " %");
            videoShare = share;
            media.setVideoShare(share);
        }
        shell.check(congestion.isSlow(now));
        if (congestion.wantsProbe()) {
            outbox.send(Envelope.newBuilder().setLinkProbe(LinkProbe.newBuilder().setId(congestion.nextProbe(now))));
        }
        linkTimer = control.after(LinkCongestionController.TICK_MS, this::watchLink);
    }

    private void sendTelemetry() {
        outbox.sendTelemetry(telemetry.read());
        telemetryTimer = control.after(TELEMETRY_MS, this::sendTelemetry);
    }

    /**
     * Takes a new snapshot and tells the service and the server, if anything changed. After a refusal by the server it
     * also
     * ends the session once no recording runs.
     */
    private void updateState(DeviceState next) {
        if (next.equals(state)) return;
        state = next;
        listener.onDeviceState(state);
        if (isOnline()) outbox.send(Envelope.newBuilder().setDeviceState(state));
        else if (fsm.state() == ConnectionFsm.State.REJECTED) stopUnlessRecording();
    }

    /**
     * The server refused this phone for good. Only a running recording is worth staying for. Without one the session
     * stops, otherwise only tunnels, browsing and the stream end.
     */
    private void onRejected() {
        if (stopUnlessRecording()) return;
        tunnels.shutdown(() -> { });
        browse.close();
        // Nobody can control the stream any more, as if its owner had left.
        media.onPeerDisconnected(state.getStream().getOwnerPeerId());
    }

    /** Returns whether the session stops. */
    private boolean stopUnlessRecording() {
        if (isRecording()) return false;
        fsm.stop();
        return true;
    }

    /** Logs the event and sends it to the server, now or after the next connect. */
    private void report(DeviceEvent event) {
        String text = event.getComponent() + ": " + event.getMessage();
        if (event.getLevel() == DeviceEvent.Level.LEVEL_INFO) AppLog.i("event", event.getRequestId(), text);
        else AppLog.w("event", event.getRequestId(), text);
        outbox.sendEvent(event);
    }

    /** Ends all parts. {@link #finish} follows when media and tunnels are released, or when the time limit is over. */
    private void releaseAll() {
        network.stop();
        shell.close();
        browse.close();
        telemetry.stop();
        events.stop();
        control.after(RELEASE_LIMIT_MS, () -> {
            if (!mediaReleased && isRecording()) control.after(RECORDING_RELEASE_LIMIT_MS - RELEASE_LIMIT_MS, this::giveUp);
            else giveUp();
        });
        tunnels.shutdown(() -> {
            tunnelsReleased = true;
            finishIfReleased();
        });
        media.shutdown(() -> {
            mediaReleased = true;
            finishIfReleased();
        });
    }

    /** Whether a recording file is open or about to be, or waits for its camera. */
    private boolean isRecording() {
        RecordingState.Phase phase = state.getRecording().getPhase();
        return phase == RecordingState.Phase.PHASE_STARTING || phase == RecordingState.Phase.PHASE_ON
                || phase == RecordingState.Phase.PHASE_STOPPING;
    }

    /** The time limit is over: ends without waiting for what is still open. */
    private void giveUp() {
        AppLog.w("session", "Release took too long: media=" + mediaReleased + " tunnels=" + tunnelsReleased);
        finish();
    }

    private void finishIfReleased() {
        if (mediaReleased && tunnelsReleased) finish();
    }

    /** Ends the threads and network clients, then reports {@code STOPPED}. A second call does nothing. */
    private void finish() {
        if (fsm.state() != ConnectionFsm.State.STOPPING) return;
        slowReads.shutdownNow();
        client.dispatcher().cancelAll();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
        control.quit();
        fsm.released();
    }

    /** Passes on what stream and recording report. Called on the control thread. */
    private final class MediaEvents implements MediaController.Listener {

        @Override
        public void onStreamState(StreamState stream) {
            boolean hasPeer = stream.getPhase() == StreamState.Phase.PHASE_WAITING_FOR_PEER
                    || stream.getPhase() == StreamState.Phase.PHASE_LIVE;
            if (!hasPeer) outbox.forgetSignals();
            updateState(state.toBuilder().setStream(stream).build());
        }

        @Override
        public void onRecordingState(RecordingState sum, List<CameraRecordingState> cameras) {
            updateState(state.toBuilder().setRecording(sum)
                    .clearCameraRecordings().addAllCameraRecordings(cameras).build());
        }

        @Override
        public void onCameraList(CameraList cameras, MultiCamera limits) {
            if (iceKeyPair != null && !limits.equals(sentLimits)) sendHello();
            updateState(state.toBuilder().setCameraList(cameras).build());
        }

        @Override
        public void onCameraSettings(List<CameraSettings> settings) {
            updateState(state.toBuilder().clearCameraSettings().addAllCameraSettings(settings).build());
        }

        @Override
        public void onSignal(String peerId, Signal signal) {
            outbox.sendSignal(peerId, signal);
        }

        @Override
        public void onEvent(DeviceEvent event) {
            report(event);
        }
    }

    /** Passes on what the rules notice. Called on the control thread. */
    private final class MonitorEvents implements EventMonitor.Listener {

        @Override
        public void onEventsChanged() {
            updateState(withEvents(state));
        }

        @Override
        public void onEvent(DeviceEvent event) {
            report(event);
        }
    }

    /** Passes on what the tunnels report. Called on the control thread. */
    private final class TunnelEvents implements TunnelManager.Listener {

        @Override
        public void onTunnelsChanged() {
            updateState(state.toBuilder().clearTunnels().addAllTunnels(tunnels.states()).build());
        }

        /** Not kept while offline: the tunnel tries again when the server is reachable. */
        @Override
        public void onSignal(TunnelSignal signal) {
            if (isOnline()) outbox.send(Envelope.newBuilder().setTunnelSignal(signal));
        }

        @Override
        public void onEvent(DeviceEvent event) {
            report(event);
        }
    }

    /** Does the work for {@link ConnectionFsm}. Answers from other threads are posted to the control thread. */
    private final class Effects implements ConnectionFsm.Effects {

        @Override
        public void login(int generation) {
            login.login(new LoginClient.Listener() {
                @Override
                public void onToken(String token) {
                    control.post(() -> fsm.loginSucceeded(generation, token));
                }

                @Override
                public void onRefused(String reason) {
                    control.post(() -> fsm.loginRefused(generation, reason));
                }

                @Override
                public void onWrongVersion(String reason) {
                    control.post(() -> fsm.wrongVersion(generation, reason));
                }

                @Override
                public void onFailed(String reason) {
                    control.post(() -> fsm.loginFailed(generation, reason));
                }
            });
        }

        @Override
        public void openSocket(int generation, String token) {
            socket = new ServerSocket(client, config.server.controlUrl(), token, new ServerSocket.Listener() {
                @Override
                public void onOpen() {
                    control.post(() -> fsm.socketOpened(generation));
                }

                @Override
                public void onMessage(ByteString bytes) {
                    control.post(() -> onEnvelope(generation, bytes));
                }

                @Override
                public void onEnd(int code, String reason) {
                    control.post(() -> fsm.socketEnded(generation, code, reason));
                }
            });
        }

        @Override
        public void dropConnection() {
            login.cancel();
            if (telemetryTimer != null) telemetryTimer.cancel();
            if (linkTimer != null) linkTimer.cancel();
            if (socket != null) socket.close();
            socket = null;
            // Nobody could see or stop it any more.
            shell.close();
            browse.closeSession();
            iceKeyPair = null;
        }

        @Override
        public void startRetryTimer(int generation, long delayMs) {
            retryTimer = control.after(delayMs, () -> fsm.retryTimerFired(generation));
        }

        @Override
        public void cancelRetryTimer() {
            if (retryTimer != null) retryTimer.cancel();
        }

        @Override
        public void release() {
            releaseAll();
        }

        @Override
        public void onState(ConnectionFsm.State next, String reason) {
            if (next == ConnectionFsm.State.ONLINE) greetServer();
            listener.onState(next, reason);
            if (next == ConnectionFsm.State.REJECTED) onRejected();
        }
    }
}
