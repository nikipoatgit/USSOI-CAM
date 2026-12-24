package com.github.nikipo.ussoi.browse;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Started by Android once the user has given notification access. Fills the history while the user allows it. */
public final class NotificationListener extends NotificationListenerService {

    /** Main thread only. */
    private static NotificationListener connected;

    private final Map<String, String> appNames = new HashMap<>();

    /** The switch was turned on: takes what is showing now. Main thread. */
    public static void turnedOn(Context context) {
        if (connected != null) connected.readAll();
        else requestRebind(new ComponentName(context, NotificationListener.class));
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
        if (!isWanted()) return;
        NotificationHistory.Posted read = read(posted);
        if (read != null) NotificationHistory.of(this).posted(read);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification removed) {
        if (isWanted()) NotificationHistory.of(this).removed(removed.getKey());
    }

    private void readAll() {
        if (!isWanted()) return;
        try {
            List<NotificationHistory.Posted> all = new ArrayList<>();
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification posted : active) {
                NotificationHistory.Posted read = read(posted);
                if (read != null) all.add(read);
            }
            NotificationHistory.of(this).showing(all);
        } catch (RuntimeException e) {
            // Access was taken away in this moment, or there is too much to hand over.
            AppLog.w("notifications", "Cannot be read: " + e.getClass().getSimpleName());
        }
    }

    private boolean isWanted() {
        try {
            return Settings.get(this).isShared(Settings.Shared.NOTIFICATIONS);
        } catch (Settings.Unavailable e) {
            return false;
        }
    }

    /** Null for what is not worth keeping: ongoing ones, progress bars, group summaries and those of this app. */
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
