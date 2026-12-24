package com.github.nikipo.ussoi.system;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.TunnelState;

/** The runtime permissions the app uses, and what is lost without each. */
public final class Permissions {

    public static final class Need {
        public final String[] names;
        public final int title;
        public final int reason;

        Need(int title, int reason, String... names) {
            this.names = names;
            this.title = title;
            this.reason = reason;
        }
    }

    private Permissions() {
    }

    /** @param tunnels the selected ones: Bluetooth matters only if one of them uses it */
    public static List<Need> missing(Context context, List<TunnelConfig> tunnels) {
        List<Need> missing = new ArrayList<>();
        for (Need need : all(usesBluetooth(tunnels))) {
            boolean granted = false;
            // For location, approximate access already helps and is handled below; the other groups have one name.
            for (String name : need.names) granted |= has(context, name);
            if (!granted) missing.add(need);
        }
        if (hasLocation(context) && !has(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
            // Android ignores a question for precise access alone.
            missing.add(new Need(R.string.perm_precise, R.string.perm_precise_why,
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION));
        }
        return missing;
    }

    public static boolean has(Context context, String permission) {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasLocation(Context context) {
        return has(context, Manifest.permission.ACCESS_FINE_LOCATION)
                || has(context, Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    /** To everything in the shared storage, for the remote shell and for downloads. */
    public static boolean hasAllFiles(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? Environment.isExternalStorageManager()
                : has(context, Manifest.permission.WRITE_EXTERNAL_STORAGE);
    }

    /** Whether Android lets this app read what the user wants to share. */
    public static boolean has(Context context, Settings.Shared what) {
        switch (what) {
            case FILES:
                return hasAllFiles(context);
            case MESSAGES:
                return has(context, Manifest.permission.READ_SMS);
            case NOTIFICATIONS:
                return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.getPackageName());
            default:
                return has(context, Manifest.permission.READ_CONTACTS);
        }
    }

    private static boolean usesBluetooth(List<TunnelConfig> tunnels) {
        for (TunnelConfig tunnel : tunnels) if (tunnel.kind == TunnelState.Kind.KIND_BLUETOOTH) return true;
        return false;
    }

    private static List<Need> all(boolean bluetooth) {
        List<Need> needs = new ArrayList<>();
        needs.add(new Need(R.string.perm_camera, R.string.perm_camera_why, Manifest.permission.CAMERA));
        needs.add(new Need(R.string.perm_microphone, R.string.perm_microphone_why, Manifest.permission.RECORD_AUDIO));
        needs.add(new Need(R.string.perm_location, R.string.perm_location_why,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION));
        if (bluetooth && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needs.add(new Need(R.string.perm_bluetooth, R.string.perm_bluetooth_why,
                    Manifest.permission.BLUETOOTH_CONNECT));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needs.add(new Need(R.string.perm_notifications, R.string.perm_notifications_why,
                    Manifest.permission.POST_NOTIFICATIONS));
        } else {
            // Newer versions have READ_BASIC_PHONE_STATE, which needs no question.
            needs.add(new Need(R.string.perm_phone, R.string.perm_phone_why, Manifest.permission.READ_PHONE_STATE));
        }
        return needs;
    }
}
