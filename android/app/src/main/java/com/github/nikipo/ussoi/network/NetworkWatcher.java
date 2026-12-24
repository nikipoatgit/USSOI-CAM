package com.github.nikipo.ussoi.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;

import androidx.annotation.NonNull;

/**
 * Tells when the phone moves to another default network. Calls back on a system thread. The session uses it to connect
 * again at once instead of waiting for the old connection to time out.
 */
public final class NetworkWatcher {

    private final ConnectivityManager manager;
    private final Runnable onNewNetwork;
    /** The default network as last seen. {@code null} while there is none. */
    private Network current;

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            synchronized (NetworkWatcher.this) {
                if (network.equals(current)) return;
                current = network;
            }
            onNewNetwork.run();
        }

        @Override
        public void onLost(@NonNull Network network) {
            synchronized (NetworkWatcher.this) {
                if (network.equals(current)) current = null;
            }
        }
    };

    /** @param onNewNetwork runs on a system thread, also when a network returns after none was there */
    public NetworkWatcher(Context context, Runnable onNewNetwork) {
        this.manager = context.getSystemService(ConnectivityManager.class);
        this.onNewNetwork = onNewNetwork;
    }

    /** Starts watching. The network in use at this moment is not reported. */
    public void start() {
        synchronized (this) {
            current = manager.getActiveNetwork();
        }
        manager.registerDefaultNetworkCallback(callback);
    }

    /** Ends the watching. Call it once, after {@link #start()}. */
    public void stop() {
        manager.unregisterNetworkCallback(callback);
    }
}
