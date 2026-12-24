package com.github.nikipo.ussoi.ui;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.github.nikipo.ussoi.network.ServerDiscovery;

/**
 * Keeps the search and what it found while the phone is rotated. {@link MainActivity} starts and stops the search; this
 * class stops it for good when the screen is closed.
 */
public final class ServerDiscoveryViewModel extends AndroidViewModel {

    final ServerDiscovery discovery;

    public ServerDiscoveryViewModel(@NonNull Application app) {
        super(app);
        discovery = new ServerDiscovery(app);
    }

    @Override
    protected void onCleared() {
        discovery.stop();
    }
}
