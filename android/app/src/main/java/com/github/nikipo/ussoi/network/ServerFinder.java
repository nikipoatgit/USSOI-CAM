package com.github.nikipo.ussoi.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.github.nikipo.ussoi.logging.AppLog;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Looks for ground stations that announce themselves on the local network. Main thread only. */
public final class ServerFinder {

    private static final String TYPE = "_ussoi._tcp";
    /** Waits until the networks have settled, and skips a search that is stopped again at once. */
    private static final long SETTLE_MS = 300;
    private static final long RETRY_MS = 5_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final NsdManager nsd;
    private final ConnectivityManager connectivity;
    private final WifiManager.MulticastLock multicast;
    private final MutableLiveData<List<FoundServer>> servers = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Boolean> onWifi = new MutableLiveData<>(true);
    private final Runnable searchAgain = this::search;
    private WifiWatcher wifi;
    private Search search;

    public ServerFinder(Context context) {
        Context app = context.getApplicationContext();
        nsd = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
        connectivity = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        multicast = ((WifiManager) app.getSystemService(Context.WIFI_SERVICE)).createMulticastLock("ussoi:finder");
        multicast.setReferenceCounted(false);
    }

    public LiveData<List<FoundServer>> servers() {
        return servers;
    }

    public LiveData<Boolean> onWifi() {
        return onWifi;
    }

    public void start() {
        if (wifi != null) return;
        // From Android 14 on the system does this itself.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.TIRAMISU) multicast.acquire();
        wifi = new WifiWatcher();
        connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifi);
        searchAfter(SETTLE_MS);
    }

    public void stop() {
        if (wifi == null) return;
        connectivity.unregisterNetworkCallback(wifi);
        wifi = null;
        main.removeCallbacks(searchAgain);
        endSearch();
        if (multicast.isHeld()) multicast.release();
    }

    private void searchAfter(long delayMs) {
        main.removeCallbacks(searchAgain);
        main.postDelayed(searchAgain, delayMs);
    }

    private void search() {
        endSearch();
        onWifi.setValue(!wifi.networks.isEmpty());
        search = new Search();
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, search);
    }

    private void endSearch() {
        if (search == null) return;
        search.end();
        search = null;
        servers.setValue(new ArrayList<>());
    }

    /** A search does not reliably survive a change of the network, so each change starts a new one. */
    private final class WifiWatcher extends ConnectivityManager.NetworkCallback {

        final Set<Network> networks = new HashSet<>();

        @Override
        public void onAvailable(@NonNull Network network) {
            main.post(() -> changed(networks.add(network)));
        }

        @Override
        public void onLost(@NonNull Network network) {
            main.post(() -> changed(networks.remove(network)));
        }

        private void changed(boolean different) {
            if (different && wifi == this) searchAfter(SETTLE_MS);
        }
    }

    /** One run of the search. Android does not allow a listener to be used twice. */
    private final class Search implements NsdManager.DiscoveryListener, ServiceResolver.Listener {

        private final Map<String, FoundServer> found = new LinkedHashMap<>();
        private final ServiceResolver resolver = ServiceResolver.create(nsd, main, this);

        void end() {
            resolver.close();
            try {
                nsd.stopServiceDiscovery(this);
            } catch (IllegalArgumentException e) {
                // It never started or Android has ended it.
            }
        }

        @Override
        public void onDiscoveryStarted(String type) {
        }

        @Override
        public void onServiceFound(NsdServiceInfo service) {
            ifCurrent(() -> resolver.add(keyOf(service), service));
        }

        @Override
        public void onServiceLost(NsdServiceInfo service) {
            ifCurrent(() -> {
                resolver.remove(keyOf(service));
                onGone(keyOf(service));
            });
        }

        @Override
        public void onStartDiscoveryFailed(String type, int error) {
            AppLog.w("finder", "The search did not start: " + error);
            ifCurrent(() -> searchAfter(RETRY_MS));
        }

        @Override
        public void onDiscoveryStopped(String type) {
            ifCurrent(() -> searchAfter(RETRY_MS));
        }

        @Override
        public void onStopDiscoveryFailed(String type, int error) {
            AppLog.w("finder", "The search did not stop: " + error);
        }

        @Override
        public void onAddress(String key, List<InetAddress> hosts, NsdServiceInfo info) {
            FoundServer server = FoundServer.from(info.getServiceName(), hosts, info.getPort(), info.getAttributes());
            if (server == null) {
                onGone(key);
                return;
            }
            found.put(key, server);
            servers.setValue(new ArrayList<>(found.values()));
        }

        @Override
        public void onGone(String key) {
            if (found.remove(key) != null) servers.setValue(new ArrayList<>(found.values()));
        }

        private void ifCurrent(Runnable task) {
            main.post(() -> {
                if (search == this) task.run();
            });
        }

        private String keyOf(NsdServiceInfo service) {
            // The same name can be found on two networks.
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? service.getServiceName() + "@" + service.getNetwork() : service.getServiceName();
        }
    }
}
