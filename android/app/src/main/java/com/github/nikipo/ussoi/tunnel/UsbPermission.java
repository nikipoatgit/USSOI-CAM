package com.github.nikipo.ussoi.tunnel;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.util.HashSet;
import java.util.Set;

/**
 * Shows Android's USB question. The answer is not awaited: the next attempt sees whether access was given.
 * {@link TunnelManager} has one for all its tunnels, and the dialog that adds a USB tunnel makes its own.
 */
public final class UsbPermission {

    private final Context context;
    private final UsbManager manager;
    /** Names of the devices the user was already asked about. A device gets a new name each time it is plugged in. */
    private final Set<String> asked = new HashSet<>();

    public UsbPermission(Context context) {
        this.context = context;
        this.manager = context.getSystemService(UsbManager.class);
    }

    /** Asks once per plug-in, so that retries do not put up question after question. */
    synchronized void requestOnce(UsbDevice device) {
        if (asked.add(device.getDeviceName())) request(device);
    }

    /** Asks in any case, also if the user was asked before. */
    public void request(UsbDevice device) {
        int mutable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? PendingIntent.FLAG_MUTABLE : 0;
        Intent answer = new Intent(context.getPackageName() + ".USB_PERMISSION").setPackage(context.getPackageName());
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, answer, mutable));
    }

    /** The operator starts the tunnel again, so a refusal may be reconsidered. */
    synchronized void allowNewRequest() {
        asked.clear();
    }
}
