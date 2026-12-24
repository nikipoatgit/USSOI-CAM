package com.github.nikipo.ussoi.system;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.telephony.TelephonyManager;

import com.github.nikipo.ussoi.logging.AppLog;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import ussoi.v1.CellInfo;
import ussoi.v1.DeviceIdentity;
import ussoi.v1.DeviceInfo;
import ussoi.v1.Response;
import ussoi.v1.StorageVolume;

/**
 * What the phone is, and its memory, storage and cells right now. {@code Session} sends the first in its hello after
 * each connection, and the second when somebody asks for it.
 */
public final class DeviceDetails {

    private DeviceDetails() {
    }

    /**
     * What does not change while the app runs: maker, model, Android version, processor and SIM. Fast enough for the
     * control thread.
     */
    public static DeviceIdentity identity(Context context) {
        TelephonyManager telephony = context.getSystemService(TelephonyManager.class);
        String processor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL : Build.HARDWARE;
        DeviceIdentity.Builder out = DeviceIdentity.newBuilder()
                .setManufacturer(Build.MANUFACTURER)
                .setModel(Build.MODEL)
                .setAndroidVersion(Build.VERSION.RELEASE)
                .setSdkVersion(Build.VERSION.SDK_INT)
                .setProcessor(processor)
                .addAllAbis(Arrays.asList(Build.SUPPORTED_ABIS))
                .setCpuCoreCount(Runtime.getRuntime().availableProcessors());
        if (telephony != null) {
            if (telephony.getSimOperatorName() != null) out.setSimOperator(telephony.getSimOperatorName());
            out.setSimState(simState(telephony.getSimState()));
        }
        return out.build();
    }

    /**
     * Memory, storage and cells at this moment, as the answer to a {@code get_device_info} request.
     * Reads disks and the radio, so call it on a background thread.
     */
    public static Response info(Context context) {
        DeviceInfo.Builder out = DeviceInfo.newBuilder();
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        context.getSystemService(ActivityManager.class).getMemoryInfo(memory);
        out.setRamTotalBytes(memory.totalMem).setRamFreeBytes(memory.availMem);
        addVolume(out, "Internal", Environment.getDataDirectory());
        File[] volumes = context.getExternalFilesDirs(null);
        // The first entry is on the internal storage; a volume that is not ready is null.
        for (int i = 1; i < volumes.length; i++) if (volumes[i] != null) addVolume(out, "SD card", volumes[i]);
        addCells(out, context);
        return Response.newBuilder().setDeviceInfo(out).build();
    }

    /** Adds the size of one storage, or nothing if it cannot be read. */
    private static void addVolume(DeviceInfo.Builder out, String label, File path) {
        try {
            StatFs stat = new StatFs(path.getPath());
            out.addStorage(StorageVolume.newBuilder().setLabel(label)
                    .setTotalBytes(stat.getTotalBytes()).setFreeBytes(stat.getAvailableBytes()));
        } catch (IllegalArgumentException e) {
            AppLog.w("info", label + " storage cannot be read");
        }
    }

    /** Adds the cells the phone sees. Android shows them only to apps with precise location. */
    @SuppressLint("MissingPermission")
    private static void addCells(DeviceInfo.Builder out, Context context) {
        TelephonyManager telephony = context.getSystemService(TelephonyManager.class);
        if (telephony == null || !Permissions.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return;
        try {
            List<android.telephony.CellInfo> cells = telephony.getAllCellInfo();
            if (cells == null) return;
            for (android.telephony.CellInfo cell : cells) {
                CellInfo read = CellReader.read(cell);
                if (read != null) out.addCells(read);
            }
        } catch (RuntimeException e) {
            // Some phone makers' radio services throw here.
            AppLog.e("info", "Cells cannot be read", e);
        }
    }

    private static String simState(int state) {
        switch (state) {
            case TelephonyManager.SIM_STATE_READY:
                return "ready";
            case TelephonyManager.SIM_STATE_ABSENT:
                return "absent";
            case TelephonyManager.SIM_STATE_PIN_REQUIRED:
            case TelephonyManager.SIM_STATE_PUK_REQUIRED:
                return "locked";
            case TelephonyManager.SIM_STATE_NETWORK_LOCKED:
                return "network locked";
            default:
                return "unknown";
        }
    }
}
