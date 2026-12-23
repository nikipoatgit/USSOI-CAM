package com.github.nikipo.ussoi.service;

import android.Manifest;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;

import com.github.nikipo.ussoi.system.Permissions;

/** What the service tells Android it does in the foreground. */
final class ForegroundTypes {

    private ForegroundTypes() {
    }

    /** Everything whose permission is granted; Android refuses the others. */
    static int allowed(Context context) {
        int types = connectedDevice();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Permissions.hasLocation(context)) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Permissions.has(context, Manifest.permission.CAMERA)) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            if (Permissions.has(context, Manifest.permission.RECORD_AUDIO)) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
        }
        return types;
    }

    /** Serial tunnels only, which Android also allows from the background. */
    static int connectedDevice() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
    }
}
