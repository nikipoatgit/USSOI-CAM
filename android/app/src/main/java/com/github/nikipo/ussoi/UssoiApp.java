package com.github.nikipo.ussoi;

import android.app.Application;
import android.util.Log;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.media.MediaLog;
import com.github.nikipo.ussoi.browse.NotificationListener;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.storage.StorageFolder;

/**
 * The process of the app. It starts logging before anything else runs, and sends the log of the media code to
 * {@link AppLog}. It also makes sure that notifications are heard, if the user allows it.
 */
public final class UssoiApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.start(this, () -> new StorageFolder(this, Settings.get(this)).logs());
        MediaLog.setSink((priority, component, requestId, message, cause) -> {
            if (priority >= Log.ERROR) AppLog.e(component, requestId, message, cause);
            else if (priority == Log.WARN) AppLog.w(component, requestId, cause == null ? message : message + ": " + cause);
            else AppLog.i(component, requestId, message);
        });
        AppLog.i("app", "USSOI " + BuildConfig.VERSION_NAME + " process started");
        NotificationListener.checkSoon(this);
    }
}
