package com.github.nikipo.ussoi.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;

import androidx.annotation.NonNull;

/** Tells when the phone moves to another default network. Calls back on a system thread. */
public final class NetworkWatcher {

    private final ConnectivityManager manager;
    private final Runnable onNewNetwork;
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

    public NetworkWatcher(Context context, Runnable onNewNetwork) {
        this.manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.onNewNetwork = onNewNetwork;
    }

    public void start() {
        synchronized (this) {
            current = manager.getActiveNetwork();
        }
        manager.registerDefaultNetworkCallback(callback);
    }

    public void stop() {
        manager.unregisterNetworkCallback(callback);
    }
}
