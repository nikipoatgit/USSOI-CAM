package ussoi.device;

import com.google.protobuf.InvalidProtocolBufferException;
import io.netty.util.concurrent.EventExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import ussoi.Text;
import ussoi.Version;
import ussoi.auth.Role;
import ussoi.db.DeviceStore;
import ussoi.db.EventLog;
import ussoi.db.TelemetryLog;
import ussoi.device.PendingRequests.Pending;
import ussoi.tunnel.Tunnels;
import ussoi.v1.DeviceEvent;
import ussoi.v1.DeviceHello;
import ussoi.v1.DeviceOnline;
import ussoi.v1.DeviceState;
import ussoi.v1.Envelope;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.GetInfo;
import ussoi.v1.PeerGone;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.ServerHello;
import ussoi.v1.StreamState;
import ussoi.v1.TunnelState;
import ussoi.ws.CloseCode;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * One phone and the browsers that watch it. All state belongs to one event loop: public methods may be
 * called from any thread and only hand over to it.
 */
public final class DeviceSession {
    private static final int REQUEST_TIMEOUT_S = 10;
    private static final int MAX_REQUEST_ID = 64;
    /** Phones send a reading every 2 s. More than this is not stored. */
    private static final long TELEMETRY_LOG_MS = 1_000;
    private static final Logger log = LoggerFactory.getLogger("Device");

    private record Refusal(ErrorCode code, String message) {}

    private final String deviceId;
    private final EventExecutor loop;
    private final DeviceStore store;
    private final Tunnels tunnels;
    private final IceServers ice;
    private final EventLog events;
    private final TelemetryLog telemetry;

    private final DeviceLink link = new DeviceLink();
    private final PendingRequests pending = new PendingRequests();
    private final Map<String, Browser> browsers = new LinkedHashMap<>();
    private final Map<String, String> tunnelNames = new HashMap<>();
    private Peer phone;
    private DeviceHello hello;
    private DeviceState state;
    private String orphanedOwner = "";
    private boolean removed;
    private long telemetryLoggedAt;
    private volatile boolean online;

    DeviceSession(DeviceStore.Device device, EventExecutor loop, DeviceStore store, Tunnels tunnels,
                  IceServers ice, EventLog events, TelemetryLog telemetry) {
        this.deviceId = device.deviceId();
        this.loop = loop;
        this.store = store;
        this.tunnels = tunnels;
        this.ice = ice;
        this.events = events;
        this.telemetry = telemetry;
        try {
            hello = device.hello() == null ? null : DeviceHello.parseFrom(device.hello());
            state = device.state() == null ? null : DeviceState.parseFrom(device.state());
        } catch (InvalidProtocolBufferException e) {
            log.warn("{}: stored state is not readable and is ignored", deviceId);
        }
    }

    public boolean online() {
        return online;
    }

    public CompletableFuture<List<Browser>> browsers() {
        return CompletableFuture.supplyAsync(() -> List.copyOf(browsers.values()), loop);
    }

    // ---- Phone ----

    public void phoneConnected(Peer peer) {
        loop.execute(() -> {
            if (removed) {
                peer.close(CloseCode.LOGIN_AGAIN, "this device was removed");
                return;
            }
            Peer old = phone;
            phone = peer;
            orphanedOwner = "";
            if (old != null) {
                old.close(CloseCode.REPLACED, "replaced by a newer connection");
                failAllPending("The phone reconnected before it answered. Try again.");
            }
            transition(DeviceLink.Event.CONNECTED, old == null ? "phone connected" : "phone connection replaced");
            greetPhone();
        });
    }

    public void phoneDisconnected(Peer peer) {
        loop.execute(() -> {
            if (peer != phone) return;
            phone = null;
            transition(DeviceLink.Event.DISCONNECTED, "phone connection closed");
            failAllPending("The phone went offline before it answered.");
            save();
        });
    }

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
                default -> log.warn("{}: phone may not send {}, ignored", deviceId, envelope.getBodyCase());
            }
        });
    }

    private void onHello(Envelope envelope) {
        transition(DeviceLink.Event.HELLO, "device_hello, app " + Text.clean(envelope.getDeviceHello().getAppVersion(), 20));
        hello = envelope.getDeviceHello();
        save();
        broadcast(envelope);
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

    private void registerTunnels() {
        for (TunnelState tunnel : state.getTunnelsList()) {
            String name = Text.clean(tunnel.getName(), 64);
            if (!name.equals(tunnelNames.put(tunnel.getTunnelId(), name))) {
                tunnels.register(deviceId, tunnel.getTunnelId(), name);
            }
        }
    }

    /** The owner may have left while the phone was offline or the server was down; nobody else would tell it. */
    private void releaseOrphanedStream() {
        StreamState stream = state.getStream();
        String owner = stream.getOwnerPeerId();
        boolean active = switch (stream.getPhase()) {
            case PHASE_STARTING, PHASE_WAITING_PEER, PHASE_LIVE -> true;
            default -> false;
        };
        if (!active || owner.isEmpty() || browsers.containsKey(owner) || owner.equals(orphanedOwner)) return;
        orphanedOwner = owner;
        log.info("{}: stream owner {} is gone, telling the phone", deviceId, Text.clean(owner, 32));
        sendPeerGone(owner);
    }

    private void onTelemetry(Envelope envelope) {
        broadcast(envelope);
        long now = System.currentTimeMillis();
        if (Math.abs(now - telemetryLoggedAt) < TELEMETRY_LOG_MS) return;
        telemetryLoggedAt = now;
        telemetry.add(deviceId, now, envelope.getTelemetry());
    }

    private void onEvent(Envelope envelope) {
        DeviceEvent event = envelope.getDeviceEvent();
        String rid = PendingRequests.originalId(event.getRequestId());
        EventLog.Level level = switch (event.getLevel()) {
            case LEVEL_ERROR -> EventLog.Level.ERROR;
            case LEVEL_WARN -> EventLog.Level.WARN;
            default -> null;
        };
        if (level != null) {
            events.add(level, "phone." + Text.clean(event.getComponent(), 32), event.getMessage(), deviceId, null, rid);
        }
        broadcast(envelope.toBuilder().setDeviceEvent(event.toBuilder().setRequestId(rid)).build());
    }

    private void onResponse(Envelope envelope) {
        String phoneId = envelope.getRequestId();
        // Also if the browser that asked has left meanwhile.
        if (!envelope.getResponse().hasInfo()) {
            events.setResult(deviceId, PendingRequests.originalId(phoneId), envelope.getResponse().hasError()
                    ? envelope.getResponse().getError().getMessage() : "ok");
        }
        List<Pending> waiting = pending.take(phoneId);
        if (waiting == null) {
            log.warn("{}: answer nobody waits for, dropped rid={}", deviceId, Text.clean(phoneId, 80));
            return;
        }
        boolean failed = envelope.getResponse().hasError();
        for (Pending p : waiting) {
            log.info("{}: {} answered {} rid={}", deviceId, p.command(),
                    failed ? envelope.getResponse().getError().getCode() : "ok", p.requestId());
            Browser asker = browsers.get(p.peerId());
            if (asker != null) {
                asker.peer().send(envelope.toBuilder().setPeerId(p.peerId()).setRequestId(p.requestId()).build());
            }
        }
    }

    private void onPhoneSignal(Envelope envelope) {
        Browser browser = browsers.get(envelope.getPeerId());
        if (browser != null) browser.peer().send(envelope);
        else log.debug("{}: signal for a browser that left, dropped", deviceId);
    }

    // ---- Browsers ----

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

    public void browserDisconnected(Browser browser) {
        loop.execute(() -> {
            if (browsers.remove(browser.peerId()) == null) return;
            log.info("{}: browser {} left", deviceId, browser.peerId());
            pending.dropPeer(browser.peerId());
            if (phone != null) sendPeerGone(browser.peerId());
        });
    }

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

    private void onRequest(Browser browser, Envelope envelope) {
        String rid = envelope.getRequestId();
        Request request = envelope.getRequest();
        String command = commandName(request);
        Refusal refusal = check(browser, rid, request);
        if (refusal != null) {
            refuse(browser, rid, command, refusal.code, refusal.message);
            return;
        }
        PendingRequests.Added added = pending.add(new Pending(browser.peerId(), browser.userId(), rid, command)).orElse(null);
        if (added == null) {
            refuse(browser, rid, command, ErrorCode.ERROR_CODE_BUSY, "Too many requests are waiting for the phone. Try again shortly.");
            return;
        }
        if (!added.forward()) return;
        log.info("{}: {} from {} user={} rid={}", deviceId, command, browser.peerId(), browser.userId(), rid);
        if (!request.hasGetInfo()) {
            events.addCommand(command, CommandText.describe(request), deviceId, browser.userId(), rid);
        }
        loop.schedule(() -> onTimeout(added.phoneId()), REQUEST_TIMEOUT_S, TimeUnit.SECONDS);
        // Viewers may send get_info, so nothing of theirs is passed on.
        Envelope.Builder forPhone = request.hasGetInfo()
                ? envelope().setRequest(Request.newBuilder().setGetInfo(GetInfo.getDefaultInstance()))
                : envelope.toBuilder().setRequest(limitTakeOver(browser, request));
        phone.send(forPhone.setPeerId(browser.peerId()).setRequestId(added.phoneId()).build());
    }

    /** Why this request may not go to the phone, or null if it may. */
    private Refusal check(Browser browser, String rid, Request request) {
        if (rid.isEmpty() || !rid.equals(Text.clean(rid, MAX_REQUEST_ID))) {
            return new Refusal(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "The request has no valid request_id.");
        }
        if (request.getCmdCase() == Request.CmdCase.CMD_NOT_SET) {
            return new Refusal(ErrorCode.ERROR_CODE_UNSUPPORTED, "This server does not know that command.");
        }
        if (!request.hasGetInfo() && !browser.role().atLeast(Role.OPERATOR)) {
            return new Refusal(ErrorCode.ERROR_CODE_UNAUTHORIZED, "Viewers cannot control the phone. Ask an admin for the operator role.");
        }
        if (phone == null) return new Refusal(ErrorCode.ERROR_CODE_DEVICE_OFFLINE, "The phone is offline.");
        return null;
    }

    /** Only an admin may take a stream over from its owner. */
    private static Request limitTakeOver(Browser browser, Request request) {
        if (browser.role() == Role.ADMIN || !request.getStartStream().getTakeOver()) return request;
        return request.toBuilder().setStartStream(request.getStartStream().toBuilder().clearTakeOver()).build();
    }

    private void onTimeout(String phoneId) {
        List<Pending> waiting = pending.take(phoneId);
        if (waiting == null) return;
        for (Pending p : waiting) {
            answerError(p, ErrorCode.ERROR_CODE_TIMEOUT, "The phone did not answer within " + REQUEST_TIMEOUT_S + " seconds.");
        }
    }

    /** The proto field name, for logs. */
    static String commandName(Request request) {
        return request.getCmdCase().name().toLowerCase(Locale.ROOT);
    }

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

    /** A new greeting is the way to replace TURN credentials that will expire on a long connection. */
    void renewIceServers() {
        loop.execute(() -> {
            if (phone != null) greetPhone();
            browsers.values().forEach(this::greetBrowser);
        });
    }

    private void greetPhone() {
        phone.send(envelope().setServerHello(ServerHello.newBuilder()
                .setServerVersion(Version.SERVER).addAllIceServers(ice.forPeer(deviceId))).build());
    }

    private void greetBrowser(Browser browser) {
        ServerHello.Builder greeting = ServerHello.newBuilder()
                .setServerVersion(Version.SERVER)
                // Viewers get no video, so they need no TURN password either.
                .addAllIceServers(browser.role().atLeast(Role.OPERATOR) ? ice.forPeer(browser.peerId()) : List.of())
                .setPeerId(browser.peerId())
                .setRole(browser.role().proto())
                .setDeviceOnline(link.online());
        if (hello != null) greeting.setDevice(hello);
        if (state != null) greeting.setDeviceState(state);
        browser.peer().send(envelope().setPeerId(browser.peerId()).setServerHello(greeting).build());
    }

    /** The device was deleted. Nothing may use this session afterwards. */
    void remove() {
        loop.execute(() -> {
            removed = true;
            if (phone != null) phone.close(CloseCode.LOGIN_AGAIN, "this device was removed");
            for (Browser browser : browsers.values()) {
                browser.peer().close(CloseCode.UNKNOWN_TARGET, "this device was removed");
            }
        });
    }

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
        broadcast(envelope().setDeviceOnline(DeviceOnline.newBuilder().setOnline(online)).build());
    }

    private void save() {
        store.saveSeen(deviceId, hello == null ? null : hello.toByteArray(), state == null ? null : state.toByteArray())
                .whenComplete((ok, e) -> {
                    if (e != null) log.warn("{}: cannot save device state: {}", deviceId, e.getMessage());
                });
    }

    private void broadcast(Envelope envelope) {
        Envelope push = envelope.toBuilder().clearPeerId().clearRequestId().build();
        for (Browser browser : browsers.values()) browser.peer().send(push);
    }

    private void sendPeerGone(String peerId) {
        phone.send(envelope().setPeerId(peerId).setPeerGone(PeerGone.getDefaultInstance()).build());
    }

    private void failAllPending(String message) {
        for (Pending p : pending.takeAll()) answerError(p, ErrorCode.ERROR_CODE_DEVICE_OFFLINE, message);
    }

    private void answerError(Pending p, ErrorCode code, String message) {
        if (!p.command().equals(PendingRequests.GET_INFO)) events.setResult(deviceId, p.requestId(), message);
        Browser asker = browsers.get(p.peerId());
        if (asker != null) refuse(asker, p.requestId(), p.command(), code, message);
    }

    private void refuse(Browser browser, String rid, String command, ErrorCode code, String message) {
        // Browsers also use get_info to test a silent connection, every 15 s while the phone is offline.
        Level level = command.equals(PendingRequests.GET_INFO) ? Level.DEBUG : Level.WARN;
        log.atLevel(level).log("{}: {} from {} failed: {} rid={}", deviceId, command, browser.peerId(), code, Text.clean(rid, MAX_REQUEST_ID));
        browser.peer().send(envelope().setPeerId(browser.peerId()).setRequestId(rid)
                .setResponse(Response.newBuilder().setError(Error.newBuilder().setCode(code).setMessage(message)))
                .build());
    }

    private static Envelope.Builder envelope() {
        return Envelope.newBuilder().setProtocolVersion(Version.PROTOCOL);
    }
}
