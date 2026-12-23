package com.github.nikipo.ussoi.tunnel;

import android.content.Context;
import android.hardware.usb.UsbManager;

import com.github.nikipo.ussoi.control.Protocol;
import com.github.nikipo.ussoi.control.RequestRouter;
import com.github.nikipo.ussoi.control.Scheduler;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerSocket;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import okhttp3.OkHttpClient;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.Response;
import ussoi.v1.TunnelState;

/** The tunnels of one session, by id. Control thread only. */
public final class TunnelManager implements RequestRouter.Tunnels {

    public interface Listener {
        void onTunnelsChanged();

        void onEvent(DeviceEvent event);
    }

    private static final long RELEASE_LIMIT_MS = 7_000;

    private final Context context;
    private final Scheduler scheduler;
    private final OkHttpClient client;
    private final ServerAddress server;
    private final Supplier<String> token;
    private final Settings settings;
    private final Listener listener;
    private final UsbPermission usbPermission;
    /** Which link holds a USB device, by device name. Used by the tunnels' own threads. */
    private final Map<String, UsbLink> usbInUse = new ConcurrentHashMap<>();
    private final Map<String, Tunnel> tunnels = new LinkedHashMap<>();
    private final Map<String, String> reportedProblems = new HashMap<>();

    public TunnelManager(Context context, Scheduler scheduler, OkHttpClient client, ServerAddress server,
                         Supplier<String> token, List<TunnelConfig> configs, Settings settings, Listener listener) {
        this.context = context;
        this.scheduler = scheduler;
        this.client = client;
        this.server = server;
        this.token = token;
        this.settings = settings;
        this.listener = listener;
        this.usbPermission = new UsbPermission(context);
        for (TunnelConfig config : configs) {
            tunnels.put(config.id, new Tunnel(config, scheduler,
                    (previous, events) -> new TunnelAttempt(config.id, link(config), on -> connect(config, on),
                            previous, events), this::changed));
        }
    }

    public List<TunnelState> states() {
        List<TunnelState> states = new ArrayList<>();
        for (Tunnel tunnel : tunnels.values()) states.add(tunnel.state());
        return states;
    }

    @Override
    public void start(String requestId, String tunnelId, Consumer<Response> reply) {
        Tunnel tunnel = find(tunnelId, reply);
        if (tunnel == null) return;
        remember(tunnelId, true);
        usbPermission.allowNewRequest();
        tunnel.start(requestId, reply);
    }

    @Override
    public void stop(String requestId, String tunnelId, Consumer<Response> reply) {
        Tunnel tunnel = find(tunnelId, reply);
        if (tunnel == null) return;
        remember(tunnelId, false);
        tunnel.stop(requestId);
        List<Tunnel> one = new ArrayList<>();
        one.add(tunnel);
        whenReleased(one, released -> reply.accept(released ? Protocol.ok() : Protocol.error(
                ErrorCode.ERROR_CODE_TIMEOUT, tunnel.config.name + " is closed, but the phone has not let go of the "
                        + "device yet. If it does not open again, unplug it or restart the app.")));
    }

    /** Opens what the operator had open before Android ended the process. */
    public void reopen() {
        for (String id : settings.openTunnels()) {
            Tunnel tunnel = tunnels.get(id);
            if (tunnel != null) tunnel.start("", response -> { });
        }
    }

    /** {@link #serverReachable} follows as soon as the new network works. */
    public void networkChanged() {
        for (Tunnel tunnel : tunnels.values()) tunnel.networkChanged();
    }

    public void serverReachable() {
        for (Tunnel tunnel : tunnels.values()) tunnel.retryNow();
    }

    public void shutdown(Runnable done) {
        for (Tunnel tunnel : tunnels.values()) tunnel.stop("");
        whenReleased(new ArrayList<>(tunnels.values()), released -> {
            if (!released) AppLog.w("tunnel", "a device was not released in time");
            done.run();
        });
    }

    private Tunnel find(String id, Consumer<Response> reply) {
        Tunnel tunnel = tunnels.get(id);
        if (tunnel == null) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_NOT_FOUND, "The phone has no such tunnel selected."));
        }
        return tunnel;
    }

    private void remember(String id, boolean open) {
        Set<String> ids = settings.openTunnels();
        if (open ? ids.add(id) : ids.remove(id)) settings.setOpenTunnels(ids);
    }

    private void whenReleased(List<Tunnel> stopped, Consumer<Boolean> done) {
        List<TunnelAttempt> attempts = new ArrayList<>();
        for (Tunnel tunnel : stopped) if (tunnel.lastAttempt() != null) attempts.add(tunnel.lastAttempt());
        new Thread(() -> {
            boolean released = true;
            long end = System.nanoTime() + RELEASE_LIMIT_MS * 1_000_000;
            try {
                for (TunnelAttempt attempt : attempts) {
                    released &= attempt.awaitRelease(Math.max(0, (end - System.nanoTime()) / 1_000_000));
                }
            } catch (InterruptedException e) {
                released = false;
            }
            boolean all = released;
            scheduler.post(() -> done.accept(all));
        }, "tunnel-release").start();
    }

    private void changed(Tunnel tunnel, Error error) {
        listener.onTunnelsChanged();
        TunnelState.Phase phase = tunnel.state().getPhase();
        if (phase == TunnelState.Phase.PHASE_OPEN || phase == TunnelState.Phase.PHASE_CLOSED) {
            reportedProblems.remove(tunnel.config.id);
        }
        // Retries that fail in the same way are one problem, not one event each.
        if (error == null || error.getMessage().equals(reportedProblems.put(tunnel.config.id, error.getMessage()))) {
            return;
        }
        listener.onEvent(DeviceEvent.newBuilder()
                .setAtMs(System.currentTimeMillis())
                .setLevel(DeviceEvent.Level.LEVEL_WARN)
                .setComponent("tunnel")
                .setMessage(tunnel.config.name + ": " + error.getMessage())
                .setRequestId(tunnel.requestId())
                .build());
    }

    private SerialLink link(TunnelConfig config) {
        if (config.kind == TunnelState.Kind.KIND_BLUETOOTH) return new BluetoothLink(context, config.address);
        UsbManager usb = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        return new UsbLink(usb, usbPermission, usbInUse, config);
    }

    /** Runs on the tunnel's own thread. */
    private ServerSocket connect(TunnelConfig config, ServerSocket.Listener listener) {
        String current = token.get();
        // Without a login the server refuses the socket, which leads to a retry like any other loss.
        return new ServerSocket(client, server.tunnel(config.id), current == null ? "" : current, listener);
    }
}
