package com.github.nikipo.ussoi.ui;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.github.nikipo.ussoi.network.ServerFinder;

/** Keeps the search and what it found while the phone is rotated. */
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
