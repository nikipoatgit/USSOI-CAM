package com.github.nikipo.ussoi.service;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;

import com.github.nikipo.ussoi.logging.AppLog;

/**
 * Brings the service back after a reboot, an app update or when the phone ended the app, unless the user pressed Stop.
 * Android restarts a killed service by itself, but some makers prevent that, so an alarm looks as well.
 * Android calls it for the boot and the update, as the manifest says.
 */
public final class ServiceRestartReceiver extends BroadcastReceiver {

    /** The alarm. */
    private static final String ACTION_CHECK = "check";
    /** 10 minutes. Android may delay it while the phone sleeps. */
    private static final long CHECK_MS = 10 * 60_000;

    /**
     * Whether the service should be running although nobody pressed Start.
     *
     * @throws com.github.nikipo.ussoi.storage.Settings.Unavailable if the key store does not answer at the moment
     */
    public static boolean isWanted(Context context) {
        com.github.nikipo.ussoi.storage.Settings settings = com.github.nikipo.ussoi.storage.Settings.get(context);
        return settings.stayConnected() && settings.wasRunning();
    }

    /** From Android 11 an app restarted in the background gets no camera until one of its screens was visible. */
    public static boolean needsScreen() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    /** This permission is what allows an app to show a screen from the background. */
    public static boolean mayShowScreen(Context context) {
        return Settings.canDrawOverlays(context);
    }

    /**
     * Sets the alarm for the next check. Each check sets the next one.
     * Call it also when the user turns Stay connected on while the service runs: the alarm ends while it is off.
     */
    public static void watch(Context context) {
        context.getSystemService(AlarmManager.class).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + CHECK_MS, alarm(context));
    }

    /** Cancels the alarm, because the service must not start again by itself. */
    static void unwatch(Context context) {
        context.getSystemService(AlarmManager.class).cancel(alarm(context));
    }

    private static PendingIntent alarm(Context context) {
        return PendingIntent.getBroadcast(context, 0,
                new Intent(context, ServiceRestartReceiver.class).setAction(ACTION_CHECK),
                PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (!isWanted(context)) return;
        } catch (com.github.nikipo.ussoi.storage.Settings.Unavailable e) {
            AppLog.w("service", "settings cannot be read yet, looking again later: " + e.getMessage());
            watch(context);
            return;
        }
        watch(context);
        if (UssoiService.isRunning()) return;
        AppLog.i("service", "starting again after " + intent.getAction());
        try {
            UssoiService.restart(context);
        } catch (IllegalStateException | SecurityException e) {
            AppLog.w("service", "Android refused the start: " + e.getMessage());
            new ServiceNotification(context).showStopped("Android did not allow the app to start again. Tap to connect.");
        }
    }
}
