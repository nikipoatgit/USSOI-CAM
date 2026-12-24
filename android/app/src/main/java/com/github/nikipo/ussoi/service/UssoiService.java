package com.github.nikipo.ussoi.service;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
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
import com.github.nikipo.ussoi.ui.WakeActivity;

import java.util.Collections;

import ussoi.v1.DeviceState;

/** Keeps one {@link Session} running in the foreground. Everything here runs on the main thread. */
public final class UssoiService extends Service {

    static final String ACTION_STOP = "stop";
    private static final String ACTION_START = "start";
    private static final String ACTION_RESUME = "resume";
    private static final String ACTION_RESTART = "restart";
    private static final String ACTION_REFRESH = "refresh";
    /** How long WakeActivity may take before the operator is told that the camera is blocked. */
    private static final long WAKE_LIMIT_MS = 10_000;

    private static boolean running;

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

    /** Goes on where the app was when it ended. For a visible app. */
    public static void resume(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, UssoiService.class).setAction(ACTION_RESUME));
    }

    /** The same from the background. */
    static void restart(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, UssoiService.class).setAction(ACTION_RESTART));
    }

    /** Main thread only. */
    public static boolean isRunning() {
        return running;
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
        running = true;
        notification = new ServiceNotification(this);
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ussoi:session");
        wakeLock.setReferenceCounted(false);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        // Android restarts a killed service with a null intent.
        String action = intent == null ? null : intent.getAction();
        AppLog.i("service", "command " + (action == null ? "restart after process end" : action));
        if (session == null && !Settings.isAvailable(this)) {
            enterForeground();
            StayConnected.watch(this);
            end("The phone's key store does not answer. The app tries again in 10 minutes, or when you open it.");
        } else if (ACTION_STOP.equals(action)) {
            requestStop();
        } else if (ACTION_REFRESH.equals(action)) {
            if (session == null) {
                stopSelf();
            } else if (!stopping) {
                enterForeground();
                session.permissionsChanged();
            }
        } else if (action == null && !StayConnected.isWanted(this)) {
            stopSelf();
        } else {
            startSession(!ACTION_START.equals(action), action == null || ACTION_RESTART.equals(action));
        }
        return session == null || stopping ? START_NOT_STICKY : START_STICKY;
    }

    private void startSession(boolean afterProcessEnd, boolean fromBackground) {
        // Must come first in every case: Android ends an app that starts a foreground service without it.
        if (!enterForeground()) {
            end("Android did not allow the app to run in the background. Open the app and start it again.");
            return;
        }
        if (session != null) {
            startAgain = stopping && !fromBackground;
            return;
        }
        Settings settings = Settings.get(this);
        SessionConfig.Missing missing = SessionConfig.missing(settings);
        if (missing != null) {
            settings.setWasRunning(false);
            end(missing.message);
            return;
        }
        if (!afterProcessEnd) settings.setOpenTunnels(Collections.emptySet());
        settings.setWasRunning(true);
        StayConnected.watch(this);
        notification.clearStopped();
        wakeLock.acquire();
        state = State.IDLE;
        problem = "";
        refused = false;
        session = new Session(this, SessionConfig.from(this, settings), settings, afterProcessEnd,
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
        // Android 11 to 13 accept the foreground types here, but still block the camera.
        if (fromBackground && StayConnected.needsScreen()) limited = true;
        if (limited) regainCamera();
    }

    private void regainCamera() {
        if (StayConnected.mayShowScreen(this)) {
            startActivity(new Intent(this, WakeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        Session started = session;
        main.postDelayed(() -> {
            if (session != started || stopping || !limited) return;
            session.warn("Android restarted the app in the background. Camera, sound and location work again after "
                    + "somebody opens the app on the phone.");
        }, WAKE_LIMIT_MS);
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
        forgetRun();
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
            startSession(false, false);
        } else {
            if (refused) {
                forgetRun();
                notification.showStopped(problem);
            }
            leave();
        }
    }

    /** The user or the server ended it, so it must not start again by itself. */
    private void forgetRun() {
        Settings.get(this).setWasRunning(false);
        StayConnected.unwatch(this);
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
        limited = !tryForeground(ForegroundTypes.allowed(this));
        // From the background Android refuses camera, microphone and location. Serial tunnels still work, and
        // opening the app calls refresh(), which adds the rest.
        return !limited || tryForeground(ForegroundTypes.connectedDevice());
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

    @Override
    public void onDestroy() {
        running = false;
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
