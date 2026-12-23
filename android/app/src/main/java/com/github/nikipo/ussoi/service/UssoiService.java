package com.github.nikipo.ussoi.service;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import com.github.nikipo.ussoi.control.ConnectionFsm.State;
import com.github.nikipo.ussoi.control.Session;
import com.github.nikipo.ussoi.control.SessionConfig;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.system.Permissions;

import java.util.Collections;

import ussoi.v1.DeviceState;

/** Keeps one {@link Session} running in the foreground. Everything here runs on the main thread. */
public final class UssoiService extends Service {

    static final String ACTION_STOP = "stop";
    private static final String ACTION_START = "start";
    private static final String ACTION_REFRESH = "refresh";

    private final Handler main = new Handler(Looper.getMainLooper());
    private ServiceNotification notification;
    private PowerManager.WakeLock wakeLock;
    private Session session;
    private boolean stopping;
    private boolean startAgain;
    private boolean refused;
    private boolean limited;
    private State state = State.IDLE;
    private String problem = "";
    private DeviceState device = DeviceState.getDefaultInstance();

    public static void start(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, UssoiService.class).setAction(ACTION_START));
    }

    /** Call only while the service runs. */
    public static void stop(Context context) {
        context.startService(new Intent(context, UssoiService.class).setAction(ACTION_STOP));
    }

    /** The app is visible again or got a permission, so more may be allowed now. Call only while the service runs. */
    public static void refresh(Context context) {
        context.startService(new Intent(context, UssoiService.class).setAction(ACTION_REFRESH));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notification = new ServiceNotification(this);
        wakeLock = ((PowerManager) getSystemService(POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ussoi:session");
        wakeLock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        // Android restarts a killed service with a null intent.
        String action = intent == null ? null : intent.getAction();
        AppLog.i("service", "command " + (action == null ? "restart after process end" : action));
        if (ACTION_STOP.equals(action)) {
            requestStop();
        } else if (ACTION_REFRESH.equals(action)) {
            if (session == null) {
                stopSelf();
            } else if (!stopping) {
                enterForeground();
                session.permissionsChanged();
            }
        } else {
            startSession(action == null);
        }
        return session == null || stopping ? START_NOT_STICKY : START_STICKY;
    }

    private void startSession(boolean afterProcessEnd) {
        // Must come first in every case: Android ends an app that starts a foreground service without it.
        if (!enterForeground()) {
            end("Android did not allow the app to run in the background. Open the app and start it again.");
            return;
        }
        if (session != null) {
            startAgain = stopping;
            return;
        }
        Settings settings = Settings.get(this);
        SessionConfig.Missing missing = SessionConfig.missing(settings);
        if (missing != null) {
            end(missing.message);
            return;
        }
        if (!afterProcessEnd) settings.setOpenTunnels(Collections.emptySet());
        notification.clearStopped();
        wakeLock.acquire();
        state = State.IDLE;
        problem = "";
        refused = false;
        session = new Session(this, SessionConfig.from(settings), settings, afterProcessEnd,
                new Session.Listener() {
                    @Override
                    public void onState(State next, String reason) {
                        main.post(() -> onSessionState(next, reason));
                    }

                    @Override
                    public void onDeviceState(DeviceState next) {
                        main.post(() -> onDeviceStateChanged(next));
                    }
                });
        session.start();
        if (limited) {
            session.warn("Android restarted the app in the background. Camera, sound and location work again after "
                    + "somebody opens the app on the phone.");
        }
    }

    private void onSessionState(State next, String reason) {
        if (session == null) return; // the service was destroyed
        state = next;
        switch (next) {
            case BACKOFF:
                problem = reason;
                break;
            case ONLINE:
                problem = "";
                break;
            case REJECTED:
                // The session ends itself, but not before a running recording has ended.
                problem = reason;
                refused = true;
                break;
            case STOPPING:
                stopping = true;
                break;
            case STOPPED:
                onSessionEnded();
                return;
            default:
        }
        SessionStatus.publish(state, problem, device);
        notification.update(state, problem);
    }

    private void onDeviceStateChanged(DeviceState next) {
        if (session == null) return;
        device = next;
        SessionStatus.publish(state, problem, device);
    }

    private void requestStop() {
        startAgain = false;
        if (session == null) {
            stopSelf();
        } else if (!stopping) {
            stopping = true;
            session.stop();
        }
    }

    private void onSessionEnded() {
        session = null;
        stopping = false;
        SessionStatus.publish(State.STOPPED, problem, device);
        if (startAgain) {
            startAgain = false;
            startSession(false);
        } else {
            if (refused) notification.showStopped(problem);
            leave();
        }
    }

    private void end(String reason) {
        AppLog.w("service", "ended: " + reason);
        SessionStatus.publish(State.STOPPED, reason, device);
        notification.showStopped(reason);
        leave();
    }

    private void leave() {
        if (wakeLock.isHeld()) wakeLock.release();
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private boolean enterForeground() {
        limited = !tryForeground(allowedTypes());
        // From the background Android refuses camera, microphone and location. Serial tunnels still work, and
        // opening the app calls refresh(), which adds the rest.
        return !limited || tryForeground(connectedDevice());
    }

    private boolean tryForeground(int types) {
        try {
            ServiceCompat.startForeground(this, ServiceNotification.ID, notification.running(state, problem), types);
            return true;
        } catch (SecurityException | IllegalStateException | IllegalArgumentException e) {
            AppLog.w("service", "foreground types " + types + " refused: " + e.getMessage());
            return false;
        }
    }

    private int allowedTypes() {
        int types = connectedDevice();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Permissions.hasLocation(this)) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Permissions.has(this, Manifest.permission.CAMERA)) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            if (Permissions.has(this, Manifest.permission.RECORD_AUDIO)) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
        }
        return types;
    }

    private static int connectedDevice() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
    }

    @Override
    public void onDestroy() {
        // Normally the session has ended already; otherwise Android is removing the service.
        if (session != null) {
            session.stop();
            // What it still reports must not bring back the notification.
            session = null;
            SessionStatus.publish(State.STOPPED, problem, device);
        }
        if (wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
