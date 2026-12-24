package com.github.nikipo.ussoi.system;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TransportInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.CellSignalStrength;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;

import com.github.nikipo.ussoi.logging.AppLog;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import ussoi.v1.Telemetry;

/**
 * Which network carries the traffic, and how strong the signals are. {@link TelemetryReader} owns it and calls it on
 * the control thread, so nothing here may wait for the modem.
 */
final class RadioReader {

    /** In dBm. Android gives this value or a lower one when it does not know the Wi-Fi signal. */
    private static final int WIFI_UNKNOWN = -127;
    /** After this time a background reading of the cells is not sent any more. */
    private static final long CELLS_OLD_MS = 15_000;

    private final Context context;
    private final ConnectivityManager connectivity;
    private final TelephonyManager telephony;
    private final Executor slowReads;
    /** True while a background reading runs, so that they do not pile up. */
    private final AtomicBoolean readingCells = new AtomicBoolean();
    /** The strongest cell of the last background reading, in dBm; null if there was none. */
    private volatile Integer lastCellularSignalDbm;
    private volatile long cellsReadAtMs;

    /** @param slowReads for calls that may wait for the modem */
    RadioReader(Context context, Executor slowReads) {
        this.context = context;
        this.slowReads = slowReads;
        connectivity = context.getSystemService(ConnectivityManager.class);
        telephony = context.getSystemService(TelephonyManager.class);
    }

    /**
     * Adds the name of the active network and the signals. The cell signal is added also while Wi-Fi carries the
     * traffic.
     */
    void read(Telemetry.Builder out) {
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities active = network == null ? null : connectivity.getNetworkCapabilities(network);
        if (active != null) {
            if (active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                out.setNetworkType("Wi-Fi");
                Integer dbm = wifiSignalDbm(active);
                if (dbm != null) out.setWifiSignalDbm(dbm);
            } else if (active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                out.setNetworkType("Ethernet");
            } else if (active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                out.setNetworkType(cellularNetworkType());
            }
        }
        Integer cell = telephony == null ? null : cellularSignalDbm();
        if (cell != null) out.setCellularSignalDbm(cell);
    }

    /** @return in dBm, or null if unknown */
    @SuppressWarnings("deprecation")
    private Integer wifiSignalDbm(NetworkCapabilities active) {
        WifiInfo info = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            TransportInfo transport = active.getTransportInfo();
            if (transport instanceof WifiInfo) info = (WifiInfo) transport;
        } else {
            info = context.getSystemService(WifiManager.class).getConnectionInfo();
        }
        int dbm = info == null ? WIFI_UNKNOWN : info.getRssi();
        return dbm <= WIFI_UNKNOWN ? null : (Integer) dbm;
    }

    /** @return the strongest signal in dBm, or null if unknown */
    private Integer cellularSignalDbm() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return cellularSignalDbmBeforeAndroid10();
        int best = Integer.MIN_VALUE;
        SignalStrength signal = telephony.getSignalStrength();
        if (signal != null) {
            for (CellSignalStrength cell : signal.getCellSignalStrengths()) best = better(best, cell.getDbm());
        }
        return best == Integer.MIN_VALUE ? null : best;
    }

    /** Here Android may ask the modem and wait seconds for it, so this returns what the last reading found. */
    private Integer cellularSignalDbmBeforeAndroid10() {
        if (!Permissions.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null;
        if (readingCells.compareAndSet(false, true)) {
            try {
                slowReads.execute(this::readCells);
            } catch (RejectedExecutionException e) {
                readingCells.set(false); // the session is ending
            }
        }
        return SystemClock.elapsedRealtime() - cellsReadAtMs < CELLS_OLD_MS ? lastCellularSignalDbm : null;
    }

    /** Reads the cells the phone is connected to, on the thread for slow reads. */
    @SuppressLint("MissingPermission")
    private void readCells() {
        int best = Integer.MIN_VALUE;
        try {
            List<CellInfo> cells = telephony.getAllCellInfo();
            if (cells != null) {
                for (CellInfo cell : cells) if (cell.isRegistered()) best = better(best, CellReader.dbm(cell));
            }
        } catch (RuntimeException e) {
            AppLog.w("telemetry", "cells cannot be read: " + e);
        } finally {
            lastCellularSignalDbm = best == Integer.MIN_VALUE ? null : best;
            cellsReadAtMs = SystemClock.elapsedRealtime();
            readingCells.set(false);
        }
    }

    /** The stronger of the two. Leaves out values that cannot be a real signal. */
    private static int better(int best, int dbm) {
        return dbm < 0 && dbm > -200 ? Math.max(best, dbm) : best;
    }

    /** "NR", "LTE", "WCDMA" or "GSM"; "Cellular" if Android does not say which. */
    @SuppressLint("MissingPermission")
    private String cellularNetworkType() {
        boolean allowed = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                || Permissions.has(context, Manifest.permission.READ_PHONE_STATE);
        if (telephony == null || !allowed) return "Cellular";
        switch (telephony.getDataNetworkType()) {
            case TelephonyManager.NETWORK_TYPE_NR:
                return "NR";
            case TelephonyManager.NETWORK_TYPE_LTE:
                return "LTE";
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
                return "WCDMA";
            case TelephonyManager.NETWORK_TYPE_GSM:
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_EDGE:
                return "GSM";
            default:
                return "Cellular";
        }
    }
}
