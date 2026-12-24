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

/** Which network carries the traffic, and how strong the signals are. */
final class RadioReader {

    private static final int WIFI_UNKNOWN = -127;
    private static final long CELLS_OLD_MS = 15_000;

    private final Context context;
    private final ConnectivityManager connectivity;
    private final TelephonyManager telephony;
    private final Executor slowReads;
    private final AtomicBoolean readingCells = new AtomicBoolean();
    /** The strongest cell of the last background reading. */
    private volatile Integer cellsDbm;
    private volatile long cellsReadAtMs;

    /** @param slowReads for calls that may wait for the modem */
    RadioReader(Context context, Executor slowReads) {
        this.context = context;
        this.slowReads = slowReads;
        connectivity = context.getSystemService(ConnectivityManager.class);
        telephony = context.getSystemService(TelephonyManager.class);
    }

    void read(Telemetry.Builder out) {
        Network network = connectivity.getActiveNetwork();
        NetworkCapabilities active = network == null ? null : connectivity.getNetworkCapabilities(network);
        if (active != null) {
            if (active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                out.setNetworkLabel("Wi-Fi");
                Integer dbm = wifiDbm(active);
                if (dbm != null) out.setWifiDbm(dbm);
            } else if (active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                out.setNetworkLabel("Ethernet");
            } else if (active.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                out.setNetworkLabel(cellularLabel());
            }
        }
        Integer cell = telephony == null ? null : cellDbm();
        if (cell != null) out.setCellDbm(cell);
    }

    @SuppressWarnings("deprecation")
    private Integer wifiDbm(NetworkCapabilities active) {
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

    private Integer cellDbm() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return cellDbmBeforeAndroid10();
        int best = Integer.MIN_VALUE;
        SignalStrength signal = telephony.getSignalStrength();
        if (signal != null) {
            for (CellSignalStrength cell : signal.getCellSignalStrengths()) best = better(best, cell.getDbm());
        }
        return best == Integer.MIN_VALUE ? null : best;
    }

    /** Here Android may ask the modem and wait seconds for it, so this returns what the last reading found. */
    private Integer cellDbmBeforeAndroid10() {
        if (!Permissions.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) return null;
        if (readingCells.compareAndSet(false, true)) {
            try {
                slowReads.execute(this::readCells);
            } catch (RejectedExecutionException e) {
                readingCells.set(false); // the session is ending
            }
        }
        return SystemClock.elapsedRealtime() - cellsReadAtMs < CELLS_OLD_MS ? cellsDbm : null;
    }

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
            cellsDbm = best == Integer.MIN_VALUE ? null : best;
            cellsReadAtMs = SystemClock.elapsedRealtime();
            readingCells.set(false);
        }
    }

    private static int better(int best, int dbm) {
        return dbm < 0 && dbm > -200 ? Math.max(best, dbm) : best;
    }

    @SuppressLint("MissingPermission")
    private String cellularLabel() {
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
