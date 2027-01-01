package ussoi.device;

import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import ussoi.TextUtils;
import ussoi.Version;
import ussoi.alerts.AlertService;
import ussoi.auth.FrameCipher;
import ussoi.auth.Role;
import ussoi.auth.SealedBox;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.TelemetryLog;
import ussoi.device.PendingRequests.Pending;
import ussoi.tunnel.TunnelRegistry;
import ussoi.v1.DeviceEvent;
import ussoi.v1.DeviceHello;
import ussoi.v1.DevicePresence;
import ussoi.v1.DeviceState;
import ussoi.v1.Envelope;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.EventRule;
import ussoi.v1.EventTrigger;
import ussoi.v1.DeviceInfo;
import ussoi.v1.GetDeviceInfo;
import ussoi.v1.OpenBrowseSession;
import ussoi.v1.PeerDisconnected;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.ServerHello;
import ussoi.v1.ShowVideo;
import ussoi.v1.StartStream;
import ussoi.v1.StreamState;
import ussoi.v1.Telemetry;
import ussoi.v1.TunnelSignal;
import ussoi.v1.TunnelState;
import ussoi.v1.TunnelTransport;
import ussoi.v1.UpdateStream;
import ussoi.ws.CloseCode;

import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * One phone and the browsers that watch it. It passes messages between them, checks what each may do, and keeps the
 * last known state of the phone, also while it is offline.
 *
 * <p>{@link DeviceRegistry} creates it. All state belongs to one event loop: public methods may be called from any
 * thread and only hand over to it.
 */
public final class DeviceSession {
    /** How long the phone may take to answer a request. */
    private static final int REQUEST_TIMEOUT_S = 10;
    /** How long the phone must be gone before people are told. A change of network takes less. */
    private static final int OFFLINE_ALERT_S = 60;
    /** Longest id of a tunnel link, in characters. */
    private static final int MAX_LINK_ID = 64;
    /** Longest request id a browser may use, in characters. */
    private static final int MAX_REQUEST_ID = 64;
    /**
     * Shortest time between two stored readings. Phones send one every 2 s. More than one in this time is not stored.
     */
    private static final long TELEMETRY_LOG_MS = 1_000;
    private static final Logger log = LoggerFactory.getLogger("ussoi.Device");

    /** Why a request does not go to the phone. The message is shown to the user. It carries no stack trace. */
    private static final class Refusal extends Exception {
        final ErrorCode code;

        Refusal(ErrorCode code, String message) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    private final String deviceId;
    private final EventExecutor loop;
    private final DeviceStore store;
    private final TunnelRegistry tunnels;
    private final IceServerProvider ice;
    private final EventLog events;
    private final TelemetryLog telemetry;
    private final AlertService alerts;

    private final DeviceLink link = new DeviceLink();
    private final PendingRequests pending = new PendingRequests();
    /** What the server itself asked the phone for, by request id. See {@link #sendRequest}. */
    private final Map<String, CompletableFuture<Optional<String>>> asked = new HashMap<>();
    /** The newest answer to a get_device_info of the server itself. */
    private volatile DeviceInfo ownInfo = DeviceInfo.getDefaultInstance();
    /** The connected browsers by peer id. */
    private final Map<String, Browser> browsers = new LinkedHashMap<>();
    /** Last stored name of each tunnel, by tunnel id. It avoids a database write for each state. */
    private final Map<String, String> tunnelNames = new HashMap<>();
    /** The control socket of the phone, or {@code null} while it is offline. */
    private Peer phone;
    /** Public key that encrypts the ICE servers for the phone. {@code null} until its hello. */
    private ByteString phoneKey;
    /** Last hello of the phone without its key, or {@code null} if there was none. */
    private DeviceHello hello;
    /** Last state of the phone, or {@code null} if there was none. */
    private DeviceState state;
    /**
     * Stream owner that the phone was already told is gone, so that it is told once for each connection. Empty if none.
     */
    private String orphanedOwner = "";
    /** True after an admin removed the phone. New connections are then refused. */
    private boolean removed;
    private long telemetryLoggedAt;
    /** The last reading since the server started, or {@code null}, and when it came, in ms since 1970. */
    private Telemetry lastTelemetry;
    private long lastTelemetryAt;
    /** How many connections of the phone there were. */
    private int connections;
    /** Copy of the link state that other threads may read. */
    private volatile boolean online;

    /** Starts offline, with the hello and state stored for this phone. Stored data that cannot be read is ignored. */
    DeviceSession(DeviceStore.Device device, EventExecutor loop, DeviceStore store, TunnelRegistry tunnels,
                  IceServerProvider ice, EventLog events, TelemetryLog telemetry, AlertService alerts) {
        this.deviceId = device.deviceId();
        this.loop = loop;
        this.store = store;
        this.tunnels = tunnels;
        this.ice = ice;
        this.events = events;
        this.telemetry = telemetry;
        this.alerts = alerts;
        try {
            hello = device.hello() == null ? null : DeviceHello.parseFrom(device.hello());
            state = device.state() == null ? null : DeviceState.parseFrom(device.state());
        } catch (InvalidProtocolBufferException e) {
            log.warn("{}: stored state is not readable and is ignored", deviceId);
        }
    }

    /** True while the control socket of the phone is open. May be called from any thread. */
    public boolean online() {
        return online;
    }

    /** The browsers connected at this moment, as a copy. The future completes on the event loop of the session. */
    public CompletableFuture<List<Browser>> browsers() {
        return CompletableFuture.supplyAsync(() -> List.copyOf(browsers.values()), loop);
    }

    /**
     * What is known of the phone at one moment.
     *
     * @param hello empty if the phone never connected, and so is {@code state}
     * @param telemetry the last reading, or {@code null} if there was none since the server started
     * @param telemetryAt when it came, in ms since 1970
     */
    public record Snapshot(boolean online, DeviceHello hello, DeviceState state, Telemetry telemetry, long telemetryAt) {}

    /** The future completes on the event loop of the session. */
    public CompletableFuture<Snapshot> snapshot() {
        return CompletableFuture.supplyAsync(() -> new Snapshot(link.online(),
                hello == null ? DeviceHello.getDefaultInstance() : hello,
                state == null ? DeviceState.getDefaultInstance() : state, lastTelemetry, lastTelemetryAt), loop);
    }

    // ---- Phone ----

    /**
     * The control socket of the phone opened. It replaces an older one, whose open requests then fail.
     *
     * @param peer the authenticated phone. The same object must be given to the other phone methods
     */
    public void phoneConnected(Peer peer) {
        loop.execute(() -> {
            if (removed) {
                peer.close(CloseCode.LOGIN_AGAIN, "this device was removed");
                return;
            }
            Peer old = phone;
            phone = peer;
            connections++;
            phoneKey = null;
            orphanedOwner = "";
            if (old != null) {
                old.close(CloseCode.REPLACED, "replaced by a newer connection");
                failAllPending("The phone reconnected before it answered. Try again.");
            }
            transition(DeviceLink.Event.CONNECTED, old == null ? "phone connected" : "phone connection replaced");
            greetPhone();
        });
    }

    /** The control socket of the phone closed. Ignored if a newer connection has replaced it. */
    public void phoneDisconnected(Peer peer) {
        loop.execute(() -> {
            if (peer != phone) return;
            phone = null;
            phoneKey = null;
            transition(DeviceLink.Event.DISCONNECTED, "phone connection closed");
            failAllPending("The phone went offline before it answered.");
            save();
            int connection = connections;
            loop.schedule(() -> stillOffline(connection), OFFLINE_ALERT_S, TimeUnit.SECONDS);
        });
    }

    /**
     * Raises the alert that the phone cannot send itself, if its rule is on.
     *
     * @param connection the one that was lost. After a newer one there is nothing to tell
     */
    private void stillOffline(int connection) {
        if (phone != null || removed || connection != connections || state == null) return;
        Optional<EventRule> rule = state.getEventRules().getRulesList().stream().filter(r -> r.getEnabled()
                && r.getTrigger() == EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE).findFirst();
        if (rule.isEmpty()) return;
        boolean withSound = rule.get().getAlertSound();
        long now = System.currentTimeMillis();
        String message = "The phone went offline.";
        alerts.raise(deviceId, now - TimeUnit.SECONDS.toMillis(OFFLINE_ALERT_S), message, withSound);
        broadcast(envelope().setDeviceEvent(DeviceEvent.newBuilder().setTimestampMs(now).setComponent("events")
                .setLevel(DeviceEvent.Level.LEVEL_WARN).setMessage(message)
                .setTrigger(EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE).setAlertSound(withSound)).build());
    }

    /**
     * Handles one message of the phone. Everything before DeviceHello is ignored, and so are messages of a replaced
     * connection and those that a phone may not send.
     */
    public void fromPhone(Peer peer, Envelope envelope) {
        loop.execute(() -> {
            if (peer != phone) return;
            if (link.state() == DeviceLink.State.GREETING && !envelope.hasDeviceHello()) {
                log.warn("{}: {} before device_hello, ignored", deviceId, envelope.getBodyCase());
                return;
            }
            switch (envelope.getBodyCase()) {
                case DEVICE_HELLO -> onHello(envelope);
                case RESPONSE -> onResponse(envelope);
                case DEVICE_STATE -> onState(envelope);
                case TELEMETRY -> onTelemetry(envelope);
                case DEVICE_EVENT -> onEvent(envelope);
                case SIGNAL -> onPhoneSignal(envelope);
                case LINK_PROBE -> peer.send(envelope);
                case TUNNEL_SIGNAL -> onTunnelSignal(peer, envelope.getTunnelSignal());
                default -> log.warn("{}: phone may not send {}, ignored", deviceId, envelope.getBodyCase());
            }
        });
    }

    /** Keeps the key in memory only. It is taken out before the hello is stored or passed on. */
    private void onHello(Envelope envelope) {
        transition(DeviceLink.Event.HELLO, "device_hello, app "
                + TextUtils.clean(envelope.getDeviceHello().getAppVersion(), 20));
        phoneKey = envelope.getDeviceHello().getIcePublicKey();
        hello = envelope.getDeviceHello().toBuilder().clearIcePublicKey().build();
        save();
        broadcast(envelope.toBuilder().setDeviceHello(hello).build());
    }

    private void onState(Envelope envelope) {
        DeviceState previous = state;
        state = envelope.getDeviceState();
        if (previous == null || previous.getStream().getPhase() != state.getStream().getPhase()) {
            log.info("{}: stream is now {}", deviceId, state.getStream().getPhase());
            save();  // after a crash browsers would otherwise be told that a running stream is off
        }
        broadcast(envelope);
        registerTunnels();
        releaseOrphanedStream();
    }

    /** Stores tunnels that are new or have another name. */
    private void registerTunnels() {
        for (TunnelState tunnel : state.getTunnelsList()) {
            String name = TextUtils.clean(tunnel.getName(), 64);
            if (!name.equals(tunnelNames.put(tunnel.getTunnelId(), name))) {
                tunnels.register(deviceId, tunnel.getTunnelId(), name);
            }
        }
    }

    /**
     * Tells the phone if the owner of its stream is no longer connected. The owner may have left while the phone was
     * offline or the server was down; nobody else would tell it.
     */
    private void releaseOrphanedStream() {
        StreamState stream = state.getStream();
        String owner = stream.getOwnerPeerId();
        boolean active = switch (stream.getPhase()) {
            case PHASE_STARTING, PHASE_WAITING_FOR_PEER, PHASE_LIVE -> true;
            default -> false;
        };
        if (!active || owner.isEmpty() || browsers.containsKey(owner) || owner.equals(orphanedOwner)) return;
        orphanedOwner = owner;
        log.info("{}: stream owner {} is gone, telling the phone", deviceId, TextUtils.clean(owner, 32));
        sendPeerDisconnected(owner);
    }

    /** Sends the reading to the browsers and logs it, at most once in {@link #TELEMETRY_LOG_MS}. */
    private void onTelemetry(Envelope envelope) {
        broadcast(envelope);
        long now = System.currentTimeMillis();
        lastTelemetry = envelope.getTelemetry();
        lastTelemetryAt = now;
        if (Math.abs(now - telemetryLoggedAt) < TELEMETRY_LOG_MS) return;
        telemetryLoggedAt = now;
        telemetry.add(deviceId, now, envelope.getTelemetry());
    }

    /** Sends the event to the browsers. What a rule noticed becomes an alert, other warnings and errors go to the log. */
    private void onEvent(Envelope envelope) {
        DeviceEvent event = envelope.getDeviceEvent();
        String rid = PendingRequests.originalId(event.getRequestId());
        EventLog.Level level = switch (event.getLevel()) {
            case LEVEL_ERROR -> EventLog.Level.ERROR;
            case LEVEL_WARN -> EventLog.Level.WARN;
            default -> null;
        };
        if (event.getTrigger() != EventTrigger.EVENT_TRIGGER_UNSPECIFIED) {
            alerts.raise(deviceId, event.getTimestampMs(), TextUtils.clean(event.getMessage(), 300),
                    event.getAlertSound());
        } else if (level != null) {
            events.add(level, "phone." + TextUtils.clean(event.getComponent(), 32), event.getMessage(), deviceId, null,
                    rid);
        }
        broadcast(envelope.toBuilder().setDeviceEvent(event.toBuilder().setRequestId(rid)).build());
    }

    /**
     * Logs the result, then passes the answer to whoever waits for it: the server itself or one or more browsers. Each
     * browser gets it with its own request id.
     */
    private void onResponse(Envelope envelope) {
        String phoneId = envelope.getRequestId();
        // Also if the browser that asked has left meanwhile.
        if (!envelope.getResponse().hasDeviceInfo()) {
            events.setResult(deviceId, PendingRequests.originalId(phoneId), envelope.getResponse().hasError()
                    ? envelope.getResponse().getError().getMessage() : "ok");
        }
        if (asked.containsKey(phoneId)) {
            if (envelope.getResponse().hasDeviceInfo()) ownInfo = envelope.getResponse().getDeviceInfo();
            askAnswered(phoneId, envelope.getResponse().hasError()
                    ? Optional.of(envelope.getResponse().getError().getMessage()) : Optional.empty());
            return;
        }
        List<Pending> waiting = pending.take(phoneId);
        if (waiting == null) {
            log.warn("{}: answer nobody waits for, dropped rid={}", deviceId, TextUtils.clean(phoneId, 80));
            return;
        }
        boolean failed = envelope.getResponse().hasError();
        for (Pending p : waiting) {
            log.info("{}: {} answered {} rid={}", deviceId, p.command(),
                    failed ? envelope.getResponse().getError().getCode() : "ok", p.requestId());
            Browser asker = browsers.get(p.peerId());
            if (asker != null) {
                Envelope.Builder answer = envelope.toBuilder().setPeerId(p.peerId()).setRequestId(p.requestId());
                if (envelope.getResponse().hasOk()) {
                    answer.getResponseBuilder().getOkBuilder().setSealedIceServers(p.sealedIceServers());
                }
                asker.peer().send(answer.build());
            }
        }
    }

    /** Signals of a tunnel are for the server itself, which is the other end of its UDP path. */
    private void onTunnelSignal(Peer peer, TunnelSignal signal) {
        if (signal.getLinkId().isEmpty() || signal.getLinkId().length() > MAX_LINK_ID) return;
        if (!signal.hasRequest()) {
            tunnels.signal(deviceId, signal);
            return;
        }
        try {
            openUdpTunnel(peer, signal);
        } catch (Refusal refusal) {
            log.info("{}: no UDP path for tunnel {}: {}", deviceId, TextUtils.clean(signal.getTunnelId(), 64), refusal.code);
            peer.send(envelope().setTunnelSignal(signal.toBuilder().setError(
                    Error.newBuilder().setCode(refusal.code).setMessage(refusal.getMessage()))).build());
        }
    }

    /** Chooses the ICE servers, lets the tunnel make an offer and sends both to the phone. */
    private void openUdpTunnel(Peer peer, TunnelSignal request) throws Refusal {
        TunnelTransport transport = request.getRequest().getTransport();
        if (!tunnels.supportsUdp()) {
            throw new Refusal(ErrorCode.ERROR_CODE_UNSUPPORTED, "This server cannot open tunnels over UDP.");
        }
        if (transport == TunnelTransport.TUNNEL_TRANSPORT_UDP_TURN && ice.choices().isEmpty()) {
            throw new Refusal(ErrorCode.ERROR_CODE_NOT_FOUND, "There is no TURN server. An admin can add one.");
        }
        IceServerProvider.Choice choice = ice.choose(transport == TunnelTransport.TUNNEL_TRANSPORT_UDP
                ? IceServerProvider.NONE : IceServerProvider.AUTO, "tunnel").orElseThrow();
        ByteString sealed = seal(phoneKey, "ice for tunnel " + request.getLinkId() + " " + Integer.toUnsignedString(request.getPathNumber()),
                choice, ErrorCode.ERROR_CODE_INTERNAL, "The phone sent no usable key. Restart the app on the phone.");
        tunnels.openUdp(deviceId, request, IceServerProvider.forServer(choice), signal -> {
            TunnelSignal.Builder forPhone = signal.toBuilder();
            if (signal.hasOffer()) forPhone.getOfferBuilder().setSealedIceServers(sealed);
            peer.send(envelope().setTunnelSignal(forPhone).build());
        });
    }

    /** Passes signalling to the one browser it is meant for. */
    private void onPhoneSignal(Envelope envelope) {
        Browser browser = browsers.get(envelope.getPeerId());
        if (browser != null) browser.peer().send(envelope);
        else log.debug("{}: signal for a browser that left, dropped", deviceId);
    }

    /**
     * Sends a request of the server itself, such as open_shell. Browsers may not send these.
     *
     * @param userId the admin on whose behalf it is sent, for the log
     * @param register makes what is opened known to the server, just before the phone hears of it. It runs on the event
     *     loop of the session, and not at all if the phone is offline
     * @return why the phone did not do it, as text for people, or empty once it is ready. It never fails and is
     *     answered within the time of {@link #REQUEST_TIMEOUT_S}
     */
    public CompletableFuture<Optional<String>> sendRequest(Request request, String userId, Runnable register) {
        return send(() -> {
            register.run();
            return request;
        }, userId);
    }

    /**
     * Asks the phone for its memory, storage and cells. It is not logged as a command, because it changes nothing.
     *
     * @return empty if the phone is offline or did not answer. It never fails
     */
    public CompletableFuture<Optional<DeviceInfo>> deviceInfo(String userId) {
        return sendRequest(Request.newBuilder().setGetDeviceInfo(GetDeviceInfo.getDefaultInstance()).build(), userId, () -> {})
                .thenApply(problem -> problem.isPresent() ? Optional.empty() : Optional.of(ownInfo));
    }

    /**
     * Asks the phone to let an admin look at its data, with a new key that only this phone can read. The same rules as
     * for {@link #sendRequest}.
     *
     * @param register gets the key, or {@code null} for an app that does not encrypt
     */
    public CompletableFuture<Optional<String>> openBrowseSession(String id, String userId, Consumer<byte[]> register) {
        return send(() -> {
            OpenBrowseSession.Builder open = OpenBrowseSession.newBuilder().setBrowseSessionId(id);
            byte[] key = null;
            if (phoneKey == null) throw new GeneralSecurityException("no hello yet");
            if (hello.getEncryptedBrowse()) {
                key = FrameCipher.newKey();
                open.setSealedKey(ByteString.copyFrom(SealedBox.seal(phoneKey.toByteArray(), "browse for phone " + id, key)));
            }
            register.accept(key);
            return Request.newBuilder().setOpenBrowseSession(open).build();
        }, userId);
    }

    /**
     * Asks a page that this user has open for the phone to start or stop its video. Video goes from the phone to a
     * browser, so nobody else can show it. The page that already shows it goes first, then the newest one.
     *
     * @param actor who wants it, for the log
     * @return why no page was asked, as text for people, or empty once one was. Whether it did it shows the state of
     *     the phone. It never fails
     */
    public CompletableFuture<Optional<String>> showVideo(String userId, String actor, ShowVideo wish) {
        return CompletableFuture.supplyAsync(() -> {
            if (phone == null) return Optional.of("The phone is offline.");
            Browser page = ownerOfUser(userId).orElse(null);
            if (page == null) {
                for (Browser b : browsers.values()) if (b.userId().equals(userId) && b.role().atLeast(Role.OPERATOR)) page = b;
            }
            if (page == null) {
                return Optional.of("Video needs a browser to show it, and " + userId + " has no page of this phone open. Ask the"
                        + " user to open the phone in the web page of the server, then try again.");
            }
            String rid = "server-" + Tokens.random(6);
            log.info("{}: show_video on={} asked of {} user={} rid={}", deviceId, wish.getOn(), page.peerId(), actor, rid);
            events.addCommand("show_video", CommandFormatter.describe(wish), deviceId, actor, rid);
            events.setResult(deviceId, rid, "ok");
            page.peer().send(envelope().setPeerId(page.peerId()).setShowVideo(wish).build());
            return Optional.empty();
        }, loop);
    }

    /** Whether the stream of the phone belongs to a page of this user. */
    public CompletableFuture<Boolean> isStreamOf(String userId) {
        return CompletableFuture.supplyAsync(() -> ownerOfUser(userId).isPresent(), loop);
    }

    /**
     * Changes the running stream in the name of the page that owns it. The same rules as for {@link #sendRequest}.
     *
     * @param userId whose page must own it
     * @param actor who wants it, for the log
     */
    public CompletableFuture<Optional<String>> updateStream(String userId, String actor, UpdateStream update) {
        return CompletableFuture.supplyAsync(() -> ownerOfUser(userId), loop).thenCompose(owner -> owner.isEmpty()
                ? CompletableFuture.completedFuture(Optional.of("This user has no video of the phone running."))
                : send(() -> Request.newBuilder().setUpdateStream(update).build(), actor, owner.get().peerId()));
    }

    /** The page that owns the stream, if it is one of this user. Event loop only. */
    private Optional<Browser> ownerOfUser(String userId) {
        if (state == null) return Optional.empty();
        return Optional.ofNullable(browsers.get(state.getStream().getOwnerPeerId())).filter(b -> b.userId().equals(userId));
    }

    /** Makes a request of the server itself. Called on the event loop, only while the phone is connected. */
    private interface OwnRequest {
        /** @throws GeneralSecurityException if the key of the phone is not usable */
        Request make() throws GeneralSecurityException;
    }

    private CompletableFuture<Optional<String>> send(OwnRequest own, String userId) {
        return send(own, userId, "");
    }

    /** @param peerId the browser in whose name it is sent, or empty */
    private CompletableFuture<Optional<String>> send(OwnRequest own, String userId, String peerId) {
        CompletableFuture<Optional<String>> answer = new CompletableFuture<>();
        loop.execute(() -> {
            if (phone == null) {
                answer.complete(Optional.of("The phone is offline."));
                return;
            }
            Request request;
            try {
                request = own.make();
            } catch (GeneralSecurityException e) {
                answer.complete(Optional.of("The phone sent no usable key. Restart the app on the phone."));
                return;
            }
            String command = commandName(request);
            String rid = "server-" + Tokens.random(6);
            asked.put(rid, answer);
            log.info("{}: {} user={} rid={}", deviceId, command, userId, rid);
            if (!request.hasGetDeviceInfo()) events.addCommand(command, CommandFormatter.describe(request, ""), deviceId, userId, rid);
            loop.schedule(() -> askFailed(rid, "The phone did not answer within " + REQUEST_TIMEOUT_S + " seconds."),
                    REQUEST_TIMEOUT_S, TimeUnit.SECONDS);
            phone.send(envelope().setRequestId(rid).setPeerId(peerId).setRequest(request).build());
        });
        return answer;
    }

    /** Ends a request of the server with a problem, unless it is already answered. */
    private void askFailed(String rid, String problem) {
        if (!asked.containsKey(rid)) return;
        events.setResult(deviceId, rid, problem);
        askAnswered(rid, Optional.of(problem));
    }

    private void askAnswered(String rid, Optional<String> problem) {
        log.info("{}: answered {} rid={}", deviceId, problem.isEmpty() ? "ok" : "with an error", rid);
        asked.remove(rid).complete(problem);
    }

    // ---- Browsers ----

    /**
     * Adds a browser and greets it with the last known hello and state of the phone. The caller has checked that its
     * user may see this phone.
     */
    public void browserConnected(Browser browser) {
        loop.execute(() -> {
            if (removed) {
                browser.peer().close(CloseCode.UNKNOWN_TARGET, "this device was removed");
                return;
            }
            browsers.put(browser.peerId(), browser);
            log.info("{}: browser {} joined, user={} role={}", deviceId, browser.peerId(), browser.userId(), browser.role());
            greetBrowser(browser);
        });
    }

    /** Removes a browser. The phone is told, so that it ends a stream which this browser owns. */
    public void browserDisconnected(Browser browser) {
        loop.execute(() -> {
            if (browsers.remove(browser.peerId()) == null) return;
            log.info("{}: browser {} left", deviceId, browser.peerId());
            pending.dropPeer(browser.peerId());
            if (phone != null) sendPeerDisconnected(browser.peerId());
        });
    }

    /** Handles one message of a browser: a request or signalling. Anything else is ignored. */
    public void fromBrowser(Browser browser, Envelope envelope) {
        loop.execute(() -> {
            if (!browsers.containsKey(browser.peerId())) return;
            switch (envelope.getBodyCase()) {
                case REQUEST -> onRequest(browser, envelope);
                case SIGNAL -> onBrowserSignal(browser, envelope);
                default -> log.warn("{}: browser {} may not send {}, ignored", deviceId, browser.peerId(), envelope.getBodyCase());
            }
        });
    }

    /** Forwards the request, or answers it with an error. Every request gets exactly one response. */
    private void onRequest(Browser browser, Envelope envelope) {
        String command = commandName(envelope.getRequest());
        try {
            forward(browser, envelope, command);
        } catch (Refusal refusal) {
            refuse(browser, envelope.getRequestId(), command, refusal.code, refusal.getMessage());
        }
    }

    /**
     * Checks a request and sends it to the phone under an id that is unique there. For a start_stream it also chooses
     * the ICE servers and encrypts them, once for the browser and once for the phone.
     *
     * @throws Refusal if the request must not go to the phone
     */
    private void forward(Browser browser, Envelope envelope, String command) throws Refusal {
        String rid = envelope.getRequestId();
        Request request = envelope.getRequest();
        check(browser, rid, request);
        StartStream start = request.hasStartStream() ? request.getStartStream() : null;
        IceServerProvider.Choice choice = start == null ? null : choose(start, browser);
        ByteString forBrowser = start == null ? ByteString.EMPTY
                : seal(start.getIcePublicKey(), "ice for browser", choice,
                ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This page is out of date. Reload it.");
        PendingRequests.Added added = pending.add(new Pending(browser.peerId(), browser.userId(), rid, command, forBrowser))
                .orElseThrow(() -> new Refusal(ErrorCode.ERROR_CODE_BUSY,
                        "Too many requests are waiting for the phone. Try again shortly."));
        if (!added.forward()) return;
        if (start != null) request = request.toBuilder().setStartStream(forPhone(browser, start, choice, added.phoneId())).build();
        log.info("{}: {} from {} user={} rid={}", deviceId, command, browser.peerId(), browser.userId(), rid);
        if (!request.hasGetDeviceInfo()) {
            events.addCommand(command,
                    CommandFormatter.describe(envelope.getRequest(), choice == null ? "" : choice.name()),
                    deviceId, browser.userId(), rid);
        }
        loop.schedule(() -> onTimeout(added.phoneId()), REQUEST_TIMEOUT_S, TimeUnit.SECONDS);
        // Viewers may send get_device_info, so nothing of theirs is passed on.
        Envelope.Builder forPhone = request.hasGetDeviceInfo()
                ? envelope().setRequest(Request.newBuilder().setGetDeviceInfo(GetDeviceInfo.getDefaultInstance()))
                : envelope.toBuilder().setRequest(request);
        phone.send(forPhone.setPeerId(browser.peerId()).setRequestId(added.phoneId()).build());
    }

    /** Checks the request id, the command, the role of the user and that the phone is online. */
    private void check(Browser browser, String rid, Request request) throws Refusal {
        if (rid.isEmpty() || !rid.equals(TextUtils.clean(rid, MAX_REQUEST_ID))) {
            throw new Refusal(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "The request has no valid request_id.");
        }
        if (request.getCommandCase() == Request.CommandCase.COMMAND_NOT_SET) {
            throw new Refusal(ErrorCode.ERROR_CODE_UNSUPPORTED, "This server does not know that command.");
        }
        if (request.hasOpenShell() || request.hasOpenBrowseSession() || request.hasOpenDownload()
                || request.hasOpenPicture()) {
            throw new Refusal(ErrorCode.ERROR_CODE_FORBIDDEN, "This can only be opened on the admin page.");
        }
        if (!request.hasGetDeviceInfo() && !browser.role().atLeast(Role.OPERATOR)) {
            throw new Refusal(ErrorCode.ERROR_CODE_FORBIDDEN,
                    "Viewers cannot control the phone. Ask an admin for the operator role.");
        }
        if (phone == null) throw new Refusal(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, "The phone is offline.");
    }

    /**
     * Gives the ICE servers for the TURN choice of the browser. It refuses a choice that is not valid or no longer
     * exists.
     */
    private IceServerProvider.Choice choose(StartStream start, Browser browser) throws Refusal {
        if (phoneKey == null) {
            throw new Refusal(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, "The phone is still connecting. Try again.");
        }
        if (!IceServerProvider.isChoice(start.getTurnSelection())) {
            throw new Refusal(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "Choose a TURN server under Network.");
        }
        return ice.choose(start.getTurnSelection(), browser.peerId())
                .orElseThrow(() -> new Refusal(ErrorCode.ERROR_CODE_NOT_FOUND,
                "A TURN server you chose was removed. Choose again under Network."));
    }

    /**
     * The start_stream as the phone gets it. What the browser wrote in the fields of the server does not count.
     *
     * @param phoneId the request id that the phone sees. It is part of the encryption
     */
    private StartStream forPhone(Browser browser, StartStream start, IceServerProvider.Choice choice,
            String phoneId) throws Refusal {
        ByteString box;
        try {
            box = seal(phoneKey, "ice for phone " + phoneId, choice, ErrorCode.ERROR_CODE_INTERNAL,
                    "The phone sent no usable key. Restart the app on the phone.");
        } catch (Refusal refusal) {
            pending.take(phoneId);
            throw refusal;
        }
        return start.toBuilder().clearTurnSelection().clearIcePublicKey().setSealedIceServers(box)
                // Only an admin may take a stream over from its owner.
                .setTakeOver(start.getTakeOver() && browser.role() == Role.ADMIN).build();
    }

    /**
     * Encrypts the ICE servers for one receiver.
     *
     * @param key public key of the receiver
     * @param purpose the additional data of the box, as in proto/README.md
     * @param code error code of the refusal if the key cannot be used
     * @param message text of that refusal
     */
    private static ByteString seal(ByteString key, String purpose, IceServerProvider.Choice choice, ErrorCode code,
                                   String message) throws Refusal {
        byte[] servers = ussoi.v1.IceServers.newBuilder().addAllServers(choice.servers()).build().toByteArray();
        try {
            return ByteString.copyFrom(SealedBox.seal(key.toByteArray(), purpose, servers));
        } catch (GeneralSecurityException e) {
            throw new Refusal(code, message);
        }
    }

    /** Answers everyone who still waits for this request with an error. Does nothing if it was answered. */
    private void onTimeout(String phoneId) {
        List<Pending> waiting = pending.take(phoneId);
        if (waiting == null) return;
        for (Pending p : waiting) {
            answerError(p, ErrorCode.ERROR_CODE_TIMEOUT, "The phone did not answer within " + REQUEST_TIMEOUT_S + " seconds.");
        }
    }

    /**
     * The proto field name of the command, such as {@code start_stream}, for logs. The command log stores it, so
     * open_browse_session keeps the shorter name that older entries have.
     */
    static String commandName(Request request) {
        if (request.getCommandCase() == Request.CommandCase.OPEN_BROWSE_SESSION) return "open_browse";
        return request.getCommandCase().name().toLowerCase(Locale.ROOT);
    }

    /** Passes signalling to the phone. Viewers may not send any. */
    private void onBrowserSignal(Browser browser, Envelope envelope) {
        if (!browser.role().atLeast(Role.OPERATOR)) {
            log.warn("{}: signal from viewer {}, ignored", deviceId, browser.peerId());
        } else if (phone == null) {
            log.debug("{}: signal while the phone is offline, dropped", deviceId);
        } else {
            phone.send(envelope.toBuilder().setPeerId(browser.peerId()).build());
        }
    }

    // ---- Both ----

    /**
     * Greets all browsers again, because a greeting brings the names of the TURN servers. It does not disturb a stream.
     */
    void turnServersChanged() {
        loop.execute(() -> browsers.values().forEach(this::greetBrowser));
    }

    private void greetPhone() {
        phone.send(envelope().setServerHello(ServerHello.newBuilder().setServerVersion(Version.SERVER)
                .setSupportsUdpTunnels(tunnels.supportsUdp())).build());
    }

    /** Sends a full snapshot: role, peer id, TURN servers to choose from, and what is known of the phone. */
    private void greetBrowser(Browser browser) {
        ServerHello.Builder greeting = ServerHello.newBuilder()
                .setServerVersion(Version.SERVER)
                .setSupportsUdpTunnels(tunnels.supportsUdp())
                // Viewers get no video, so they have nothing to choose.
                .addAllTurnServers(browser.role().atLeast(Role.OPERATOR) ? ice.choices() : List.of())
                .setPeerId(browser.peerId())
                .setRole(browser.role().proto())
                .setDeviceOnline(link.online());
        if (hello != null) greeting.setDeviceHello(hello);
        if (state != null) greeting.setDeviceState(state);
        browser.peer().send(envelope().setPeerId(browser.peerId()).setServerHello(greeting).build());
    }

    /** The phone was deleted by an admin. Closes all its control sockets. Nothing may use this session afterwards. */
    void remove() {
        loop.execute(() -> {
            removed = true;
            if (phone != null) phone.close(CloseCode.LOGIN_AGAIN, "this device was removed");
            for (Browser browser : browsers.values()) {
                browser.peer().close(CloseCode.UNKNOWN_TARGET, "this device was removed");
            }
        });
    }

    /** Applies an event to the link. Logs it, and tells the browsers when the phone goes online or offline. */
    private void transition(DeviceLink.Event event, String reason) {
        DeviceLink.State old = link.state();
        if (!link.on(event)) {
            log.warn("{}: {} ignored in {}", deviceId, event, old);
            return;
        }
        log.info("{}: {} -> {} ({})", deviceId, old, link.state(), reason);
        if (online == link.online()) return;
        online = link.online();
        events.add(EventLog.Level.INFO, "device", online ? "online" : "offline", deviceId, null, null);
        broadcast(envelope().setDevicePresence(DevicePresence.newBuilder().setOnline(online)).build());
    }

    /** Stores the last hello and state, for browsers that come while the phone is offline or after a restart. */
    private void save() {
        store.saveSeen(deviceId, hello == null ? null : hello.toByteArray(), state == null ? null : state.toByteArray())
                .whenComplete((ok, e) -> {
                    if (e != null) log.warn("{}: cannot save device state: {}", deviceId, e.getMessage());
                });
    }

    /** Sends a push to all browsers. It is encoded once and the bytes are shared. */
    private void broadcast(Envelope envelope) {
        if (browsers.isEmpty()) return;
        byte[] push = envelope.toBuilder().clearPeerId().clearRequestId().build().toByteArray();
        for (Browser browser : browsers.values()) browser.peer().send(push);
    }

    /** Tells the phone that a browser left. Call it only while the phone is connected. */
    private void sendPeerDisconnected(String peerId) {
        phone.send(envelope().setPeerId(peerId).setPeerDisconnected(PeerDisconnected.getDefaultInstance()).build());
    }

    /** Answers every open request, of browsers and of the server, with this problem. */
    private void failAllPending(String message) {
        for (Pending p : pending.takeAll()) answerError(p, ErrorCode.ERROR_CODE_DEVICE_OFFLINE, message);
        for (String rid : List.copyOf(asked.keySet())) askFailed(rid, message);
    }

    /** Logs the problem as the result of the command and answers the browser, if it is still there. */
    private void answerError(Pending p, ErrorCode code, String message) {
        if (!p.command().equals(PendingRequests.GET_DEVICE_INFO)) events.setResult(deviceId, p.requestId(), message);
        Browser asker = browsers.get(p.peerId());
        if (asker != null) refuse(asker, p.requestId(), p.command(), code, message);
    }

    /** Sends an error response to a browser and logs it. */
    private void refuse(Browser browser, String rid, String command, ErrorCode code, String message) {
        // Browsers also use get_device_info to test a silent connection, every 15 s while the phone is offline.
        Level level = command.equals(PendingRequests.GET_DEVICE_INFO) ? Level.DEBUG : Level.WARN;
        log.atLevel(level).log("{}: {} from {} failed: {} rid={}", deviceId, command, browser.peerId(), code,
                TextUtils.clean(rid, MAX_REQUEST_ID));
        browser.peer().send(envelope().setPeerId(browser.peerId()).setRequestId(rid)
                .setResponse(Response.newBuilder().setError(Error.newBuilder().setCode(code).setMessage(message)))
                .build());
    }

    /** A new envelope with the protocol version set. */
    private static Envelope.Builder envelope() {
        return Envelope.newBuilder().setProtocolVersion(Version.PROTOCOL);
    }
}
