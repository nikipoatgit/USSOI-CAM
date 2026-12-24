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
import java.util.Collection;
import java.util.Collections;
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

/**
 * The tunnels of one session, by id. Control thread only. {@code Session} makes it from the serial devices that were
 * selected when the session started, and passes the operator's requests to it through {@code RequestRouter}.
 */
public final class TunnelManager implements RequestRouter.TunnelHandler {

    /** Tells the session what to send to the server. */
    public interface Listener {
        /** Some tunnel changed. {@link #states} gives the new states. */
        void onTunnelsChanged();

        /** A problem that the operator should read. */
        void onEvent(DeviceEvent event);
    }

    /** How long all devices together may take to be released. */
    private static final long RELEASE_LIMIT_MS = 7_000;

    private final Context context;
    private final Scheduler scheduler;
    private final OkHttpClient client;
    private final ServerAddress server;
    /** Gives the login token, or null while the phone is not logged in. Called on the tunnels' own threads. */
    private final Supplier<String> token;
    private final Settings settings;
    private final Listener listener;
    private final UsbPermission usbPermission;
    /** Which link holds a USB device, by device name. Used by the tunnels' own threads. */
    private final Map<String, UsbLink> usbInUse = new ConcurrentHashMap<>();
    /** In the order the user selected them. */
    private final Map<String, Tunnel> tunnels = new LinkedHashMap<>();
    /** The last problem sent as an event, by tunnel id. */
    private final Map<String, String> reportedProblems = new HashMap<>();

    /**
     * Makes a closed tunnel for each selected device. Nothing opens yet.
     *
     * @param token    gives the login token, or null without a login; must be safe to call from any thread
     * @param settings remembers which tunnels are open, for {@link #reopen}
     */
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

    /** The states of all tunnels, also of the closed ones. */
    public List<TunnelState> states() {
        List<TunnelState> states = new ArrayList<>();
        for (Tunnel tunnel : tunnels.values()) states.add(tunnel.state());
        return states;
    }

    /**
     * Opens a tunnel and remembers it for {@link #reopen}. Android may ask again for access to the USB device.
     *
     * @param reply gets one answer: when it is open, when the first try failed, or after a time limit
     */
    @Override
    public void start(String requestId, String tunnelId, Consumer<Response> reply) {
        Tunnel tunnel = find(tunnelId, reply);
        if (tunnel == null) return;
        remember(tunnelId, true);
        usbPermission.allowNewRequest();
        tunnel.start(requestId, reply);
    }

    /**
     * Closes a tunnel and forgets it for {@link #reopen}.
     *
     * @param reply gets one answer, once the device is released or the time limit has passed
     */
    @Override
    public void stop(String requestId, String tunnelId, Consumer<Response> reply) {
        Tunnel tunnel = find(tunnelId, reply);
        if (tunnel == null) return;
        remember(tunnelId, false);
        tunnel.stop(requestId);
        whenReleased(Collections.singletonList(tunnel), released -> reply.accept(released ? Protocol.ok() : Protocol.error(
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

    /**
     * Ends the attempts that run over the old network. {@link #serverReachable} follows as soon as the new network
     * works.
     */
    public void networkChanged() {
        for (Tunnel tunnel : tunnels.values()) tunnel.networkChanged();
    }

    /** The control connection is up, so waiting tunnels try again at once. */
    public void serverReachable() {
        for (Tunnel tunnel : tunnels.values()) tunnel.retryNow();
    }

    /**
     * Closes all tunnels at the end of the session. {@link #reopen} still knows which ones were open.
     *
     * @param done runs on the control thread once all devices are released or the time limit has passed
     */
    public void shutdown(Runnable done) {
        for (Tunnel tunnel : tunnels.values()) tunnel.stop("");
        whenReleased(tunnels.values(), released -> {
            if (!released) AppLog.w("tunnel", "a device was not released in time");
            done.run();
        });
    }

    /** Finds the tunnel, or answers with an error and returns null. */
    private Tunnel find(String id, Consumer<Response> reply) {
        Tunnel tunnel = tunnels.get(id);
        if (tunnel == null) {
            reply.accept(Protocol.error(ErrorCode.ERROR_CODE_NOT_FOUND, "The phone has no such tunnel selected."));
        }
        return tunnel;
    }

    /** Notes whether the operator wants this tunnel open. */
    private void remember(String id, boolean open) {
        Set<String> ids = settings.openTunnels();
        if (open ? ids.add(id) : ids.remove(id)) settings.setOpenTunnels(ids);
    }

    /**
     * Waits on a thread of its own until the devices are free, then goes on with the control thread.
     *
     * @param done gets false if a device was not released in time
     */
    private void whenReleased(Collection<Tunnel> stopped, Consumer<Boolean> done) {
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

    /** Passes a change on, and sends an event for a new problem. */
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
        listener.onEvent(Protocol.warning("tunnel", tunnel.requestId(),
                tunnel.config.name + ": " + error.getMessage()));
    }

    /** Makes a new link for one attempt. */
    private SerialLink link(TunnelConfig config) {
        if (config.kind == TunnelState.Kind.KIND_BLUETOOTH) return new BluetoothLink(context, config.address);
        UsbManager usb = context.getSystemService(UsbManager.class);
        return new UsbLink(usb, usbPermission, usbInUse, config);
    }

    /** Opens the socket of a tunnel to the server. Runs on the tunnel's own thread. */
    private ServerSocket connect(TunnelConfig config, ServerSocket.Listener listener) {
        String current = token.get();
        // Without a login the server refuses the socket, which leads to a retry like any other loss.
        return new ServerSocket(client, server.tunnelUrl(config.id), current == null ? "" : current, listener);
    }
}
