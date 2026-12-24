package com.github.nikipo.ussoi.ui;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.github.nikipo.ussoi.network.ServerFinder;

/**
 * Keeps the search and what it found while the phone is rotated. {@link MainActivity} starts and stops the search; this
 * class stops it for good when the screen is closed.
 */
public final class FinderModel extends AndroidViewModel {

    final ServerFinder finder;

    public FinderModel(@NonNull Application app) {
        super(app);
        finder = new ServerFinder(app);
    }

    @Override
    protected void onCleared() {
        finder.stop();
    }
}
