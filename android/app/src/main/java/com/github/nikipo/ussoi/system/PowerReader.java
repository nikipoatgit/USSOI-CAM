package com.github.nikipo.ussoi.system;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

import ussoi.v1.Telemetry;

final class PowerReader {

    private static final IntentFilter BATTERY = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);

    private final Context context;
    private final BatteryManager battery;
    private final PowerManager power;

    PowerReader(Context context) {
        this.context = context;
        battery = context.getSystemService(BatteryManager.class);
        power = context.getSystemService(PowerManager.class);
    }

    void read(Telemetry.Builder out) {
        Intent status = context.registerReceiver(null, BATTERY);
        if (status != null) {
            int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) out.setBatteryPercent(level * 100 / scale);
            int tenths = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (tenths != Integer.MIN_VALUE) out.setBatteryTempC(tenths / 10f);
            int state = status.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            Integer current = milliamps(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
                    state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL);
            if (current != null) out.setBatteryCurrentMa(current);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) out.setThermalStatus(power.getCurrentThermalStatus());
    }

    /**
     * Phones disagree on the sign and some report mA instead of µA, so the sign comes from the charging state and
     * the unit from the size. Null if the phone does not measure it.
     */
    static Integer milliamps(int raw, boolean charging) {
        if (raw == Integer.MIN_VALUE || raw == Integer.MAX_VALUE || raw == 0) return null;
        int size = Math.abs(raw);
        if (size > 20_000) size /= 1000;
        return charging ? size : -size;
    }
}
