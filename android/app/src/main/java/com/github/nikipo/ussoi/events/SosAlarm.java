package com.github.nikipo.ussoi.events;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import com.github.nikipo.ussoi.logging.AppLog;

import java.util.function.Consumer;

import ussoi.v1.AlarmState;

/**
 * SOS in Morse code, as sound at the loudest alarm volume, as light of the camera, or both. It has a thread of its own,
 * because the light takes time. Call it on any thread.
 */
final class SosAlarm {

    /** Three short, three long, three short: on and off in turn, in units. The last one is the pause between two. */
    private static final int[] SOS = {1, 1, 1, 1, 1, 3, 3, 1, 3, 1, 3, 3, 1, 1, 1, 1, 1, 7};
    private static final int UNIT_MS = 200;
    private static final int MAX_TONE_VOLUME = 100;

    private final CameraManager cameras;
    private final AudioManager audio;
    private final Consumer<AlarmState> onChange;
    private final Runnable onLightBusy;
    private final String lightId;
    private final HandlerThread thread = new HandlerThread("alarm");
    private final Handler handler;

    // All of these belong to the thread.
    private AlarmState state = AlarmState.getDefaultInstance();
    private long endsAt;
    private int step;
    private ToneGenerator tone;
    /** The volume before the alarm, or -1 if it was not changed. */
    private int oldVolume = -1;
    private boolean lightFailed;

    /**
     * @param onChange    gets what runs now, on the thread of the alarm
     * @param onLightBusy runs there when a camera needs the light itself, once for each alarm
     */
    SosAlarm(Context context, Consumer<AlarmState> onChange, Runnable onLightBusy) {
        cameras = context.getSystemService(CameraManager.class);
        audio = context.getSystemService(AudioManager.class);
        this.onChange = onChange;
        this.onLightBusy = onLightBusy;
        lightId = findLight();
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    boolean hasLight() {
        return lightId != null;
    }

    private String findLight() {
        try {
            for (String id : cameras.getCameraIdList()) {
                if (Boolean.TRUE.equals(cameras.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) return id;
            }
        } catch (CameraAccessException | RuntimeException e) {
            AppLog.w("alarm", "The light cannot be found: " + e);
        }
        return null;
    }

    /** Sets what runs, in place of what ran before. Both false ends it. */
    void set(boolean sound, boolean light, long durationMs) {
        handler.post(() -> begin(sound, light && hasLight(), SystemClock.elapsedRealtime() + durationMs));
    }

    /** Adds sound or light to what runs and never shortens it, for a rule that fires while an alarm is on. */
    void add(boolean sound, boolean light, long durationMs) {
        handler.post(() -> begin(sound || state.getSound(), light && hasLight() || state.getLight(),
                Math.max(endsAt, SystemClock.elapsedRealtime() + durationMs)));
    }

    /** Ends the alarm and the thread. */
    void release() {
        handler.post(() -> {
            begin(false, false, 0);
            thread.quitSafely();
        });
    }

    private void begin(boolean sound, boolean light, long until) {
        handler.removeCallbacksAndMessages(this);
        off();
        endsAt = sound || light ? until : 0;
        lightFailed = false;
        AlarmState next = AlarmState.newBuilder().setSound(sound).setLight(light).build();
        if (sound && !state.getSound()) openSound();
        if (!sound) closeSound();
        boolean changed = !next.equals(state);
        state = next;
        if (changed) onChange.accept(state);
        step = 0;
        if (sound || light) next();
    }

    /** One step of the pattern; even ones are on. */
    private void next() {
        if (SystemClock.elapsedRealtime() >= endsAt) {
            begin(false, false, 0);
            return;
        }
        int lengthMs = SOS[step] * UNIT_MS;
        if (step % 2 == 0) {
            if (state.getSound() && tone != null) tone.startTone(ToneGenerator.TONE_DTMF_0, lengthMs);
            if (state.getLight()) setLight(true);
        } else {
            off();
        }
        step = (step + 1) % SOS.length;
        handler.postAtTime(this::next, this, SystemClock.uptimeMillis() + lengthMs);
    }

    private void off() {
        if (tone != null) tone.stopTone();
        if (state.getLight()) setLight(false);
    }

    /** Android refuses while any app uses a camera with this light. Each step tries again. */
    private void setLight(boolean on) {
        try {
            cameras.setTorchMode(lightId, on);
        } catch (CameraAccessException | RuntimeException e) {
            if (lightFailed || !on) return;
            lightFailed = true;
            AppLog.w("alarm", "The light is not free: " + e);
            onLightBusy.run();
        }
    }

    private void openSound() {
        try {
            oldVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM);
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        } catch (SecurityException e) {
            oldVolume = -1;  // Do not disturb may forbid it. The alarm then has the volume of the user.
            AppLog.w("alarm", "The alarm volume cannot be changed: " + e.getMessage());
        }
        try {
            tone = new ToneGenerator(AudioManager.STREAM_ALARM, MAX_TONE_VOLUME);
        } catch (RuntimeException e) {
            AppLog.e("alarm", "No sound for the alarm", e);
        }
    }

    private void closeSound() {
        if (tone != null) tone.release();
        tone = null;
        if (oldVolume < 0) return;
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, oldVolume, 0);
        } catch (SecurityException e) {
            AppLog.w("alarm", "The alarm volume cannot be put back: " + e.getMessage());
        }
        oldVolume = -1;
    }
}
