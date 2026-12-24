package com.github.nikipo.ussoi.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.control.ConnectionFsm.State;
import com.github.nikipo.ussoi.ui.MainActivity;
import com.github.nikipo.ussoi.ui.StateText;

final class ServiceNotification {

    static final int ID = 1;
    private static final int STOPPED_ID = 2;
    private static final String CHANNEL = "connection";

    private final Context context;
    private final NotificationManager manager;
    private final PendingIntent open;
    private final PendingIntent stop;

    ServiceNotification(Context context) {
        this.context = context;
        manager = context.getSystemService(NotificationManager.class);
        // Made once: each one is a call to the system, and the notification changes on every reconnect.
        open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        stop = PendingIntent.getService(context, 1,
                new Intent(context, UssoiService.class).setAction(UssoiService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    context.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW));
        }
    }

    Notification running(State state, String problem) {
        return base(context.getString(StateText.of(state)), problem)
                .setOngoing(true)
                .addAction(0, context.getString(R.string.stop), stop)
                .build();
    }

    void update(State state, String problem) {
        manager.notify(ID, running(state, problem));
    }

    /** Stays after the service has ended by itself, so that the reason is not lost. */
    void showStopped(String reason) {
        manager.notify(STOPPED_ID, base(context.getString(R.string.service_ended), reason).setAutoCancel(true).build());
    }

    void clearStopped() {
        manager.cancel(STOPPED_ID);
    }

    private NotificationCompat.Builder base(String title, String text) {
        return new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_ussoi_notification_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setOnlyAlertOnce(true)
                .setContentIntent(open);
    }
}
