package com.github.nikipo.ussoi;

import android.app.Application;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;

public final class UssoiApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.start(this, () -> new StorageFolder(this, Settings.get(this)).logs());
        AppLog.i("app", "USSOI " + BuildConfig.VERSION_NAME + " process started");
    }
}
