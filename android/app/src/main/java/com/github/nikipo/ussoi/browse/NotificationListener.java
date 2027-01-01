package com.github.nikipo.ussoi.browse;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.system.Permissions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Started by Android once the user has given notification access. Fills the history while the user allows it.
 * Android runs it also while the service of this app is stopped. Only builds with {@code personalData} have it in their
 * manifest.
 */
public final class NotificationListener extends NotificationListenerService {

    /** Android usually connects within a second of the start of the process. */
    private static final long CONNECT_MS = 10_000;

    /** The running listener, or {@code null}. Main thread only. */
    private static NotificationListener connected;

    /** Names of apps by package, because looking them up is slow. */
    private final Map<String, String> appNames = new HashMap<>();

    /**
     * Takes the active notifications, because the switch was turned on. Main thread.
     * If Android has not connected the listener, it is asked to do so.
     */
    public static void turnedOn(Context context) {
        if (connected != null) connected.readAll();
        else connect(context);
    }

    /**
     * Makes sure that Android passes on notifications, if the user allows it. Call it once when the process starts, on
     * the main thread. After an update or a crash Android 7 often does not connect the listener by itself, and the
     * history would then miss everything without a sign.
     */
    public static void checkSoon(Context context) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (connected == null && isWanted(context) && Permissions.has(context, Settings.Shared.NOTIFICATIONS)) {
                AppLog.w("notifications", "Android has not connected the listener, asking again");
                connect(context);
            }
        }, CONNECT_MS);
    }

    /** Asks Android to connect. Switching the component off and on makes old versions look for it again. */
    private static void connect(Context context) {
        ComponentName listener = new ComponentName(context, NotificationListener.class);
        PackageManager packages = context.getPackageManager();
        packages.setComponentEnabledSetting(listener, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        packages.setComponentEnabledSetting(listener, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        requestRebind(listener);
    }

    @Override
    public void onListenerConnected() {
        connected = this;
        readAll();
    }

    @Override
    public void onListenerDisconnected() {
        connected = null;
    }

    @Override
    public void onDestroy() {
        connected = null;
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification posted) {
        if (!isWanted(this)) return;
        NotificationHistory.Posted read = read(posted);
        if (read != null) NotificationHistory.of(this).posted(read);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification removed) {
        if (isWanted(this)) NotificationHistory.of(this).removed(removed.getKey());
    }

    /** Gives the history all active notifications. */
    private void readAll() {
        if (!isWanted(this)) return;
        try {
            List<NotificationHistory.Posted> all = new ArrayList<>();
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification posted : active) {
                NotificationHistory.Posted read = read(posted);
                if (read != null) all.add(read);
            }
            NotificationHistory.of(this).setActive(all);
        } catch (RuntimeException e) {
            // Access was taken away in this moment, or there is too much to hand over.
            AppLog.w("notifications", "Cannot be read: " + e.getClass().getSimpleName());
        }
    }

    /** True while the user allows notifications to be seen. */
    private static boolean isWanted(Context context) {
        try {
            return Settings.get(context).isShared(Settings.Shared.NOTIFICATIONS);
        } catch (Settings.Unavailable e) {
            return false;
        }
    }

    /**
     * Takes the name of the app and the texts from a notification.
     *
     * @return {@code null} for what is not worth keeping: ongoing ones, progress bars, group summaries, empty ones and
     * those of this app
     */
    private NotificationHistory.Posted read(StatusBarNotification posted) {
        Notification notification = posted.getNotification();
        if (posted.isOngoing() || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || posted.getPackageName().equals(getPackageName())) return null;
        try {
            Bundle extras = notification.extras;
            if (extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0) return null;
            CharSequence text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (text == null || text.length() == 0) text = extras.getCharSequence(Notification.EXTRA_TEXT);
            String title = Objects.toString(extras.getCharSequence(Notification.EXTRA_TITLE), "");
            String body = Objects.toString(text, "");
            if (title.isEmpty() && body.isEmpty()) return null;
            return new NotificationHistory.Posted(posted.getKey(), appName(posted.getPackageName()), title, body,
                    posted.getPostTime());
        } catch (RuntimeException e) {
            // Apps can put anything into the extras.
            return null;
        }
    }

    /** The name the user knows, or the package if Android does not tell. */
    private String appName(String packageName) {
        String known = appNames.get(packageName);
        if (known != null) return known;
        String name = packageName;
        try {
            PackageManager packages = getPackageManager();
            name = packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            // From Android 11 other apps are hidden, except those a notification listener hears from.
        }
        appNames.put(packageName, name);
        return name;
    }
}
