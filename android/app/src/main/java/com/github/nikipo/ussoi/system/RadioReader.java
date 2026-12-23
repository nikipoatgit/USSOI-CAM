package com.github.nikipo.ussoi.system;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.telephony.CellInfo;
import android.telephony.CellSignalStrength;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;

import ussoi.v1.Telemetry;

/** Which network carries the traffic, and how strong the signals are. */
final class RadioReader {

    private static final int WIFI_UNKNOWN = -127;

    private final Context context;
    private final ConnectivityManager connectivity;
    private final TelephonyManager telephony;

    RadioReader(Context context) {
        this.context = context;
        connectivity = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        telephony = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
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
            if (active.getTransportInfo() instanceof WifiInfo) info = (WifiInfo) active.getTransportInfo();
        } else {
            info = ((WifiManager) context.getSystemService(Context.WIFI_SERVICE)).getConnectionInfo();
        }
        return info == null || info.getRssi() <= WIFI_UNKNOWN ? null : info.getRssi();
    }

    @SuppressLint("MissingPermission")
    private Integer cellDbm() {
        int best = Integer.MIN_VALUE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            SignalStrength signal = telephony.getSignalStrength();
            if (signal != null) {
                for (CellSignalStrength cell : signal.getCellSignalStrengths()) best = better(best, cell.getDbm());
            }
        } else if (Permissions.has(context, Manifest.permission.ACCESS_FINE_LOCATION)
                && telephony.getAllCellInfo() != null) {
            for (CellInfo cell : telephony.getAllCellInfo()) {
                if (cell.isRegistered()) best = better(best, CellReader.dbm(cell));
            }
        }
        return best == Integer.MIN_VALUE ? null : best;
    }

    private static int better(int best, int dbm) {
        return dbm < 0 && dbm > -200 ? Math.max(best, dbm) : best;
    }

    @SuppressLint("MissingPermission")
    private String cellularLabel() {
        boolean allowed = Permissions.has(context, Manifest.permission.READ_PHONE_STATE)
                || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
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
