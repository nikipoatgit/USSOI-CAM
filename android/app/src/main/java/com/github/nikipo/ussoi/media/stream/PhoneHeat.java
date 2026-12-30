package com.github.nikipo.ussoi.media.stream;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.PowerManager;

import com.github.nikipo.ussoi.media.MediaLog;

/** Tells the stream when Android says that the phone is hot. Before Android 10 it says nothing. */
public final class PhoneHeat {
    private final PowerManager power;
    /** {@code null} before Android 10. */
    private final PowerManager.OnThermalStatusChangedListener listener;

    /** Starts to listen, until {@link #close}. The stream is told on the thread of {@code media}. */
    public PhoneHeat(Context context, Handler media, StreamService stream) {
        power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            listener = null;
            return;
        }
        listener = status -> {
            MediaLog.i("stream", "", "thermal status " + status);
            stream.setHeat(heat(status));
        };
        power.addThermalStatusListener(media::post, listener);
    }

    /** Ends the reports. */
    public void close() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.removeThermalStatusListener(listener);
    }

    /** @param status one of Android's {@code THERMAL_STATUS_} values, from 0 to 6 */
    static PictureLayout.Heat heat(int status) {
        if (status >= PowerManager.THERMAL_STATUS_SEVERE) return PictureLayout.Heat.VERY_HOT;
        return status == PowerManager.THERMAL_STATUS_MODERATE ? PictureLayout.Heat.HOT : PictureLayout.Heat.NORMAL;
    }
}
