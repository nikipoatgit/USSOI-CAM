package com.github.nikipo.ussoi.system;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.logging.AppLog;

import ussoi.v1.Location;
import ussoi.v1.Telemetry;

/**
 * Keeps the newest GPS and network fix. Control thread only. {@link TelemetryReader} owns it and asks it for each
 * telemetry message.
 */
final class LocationReader {

    /** An older fix is not sent, because the phone may be somewhere else by now. */
    static final long MAX_AGE_MS = 30_000;

    private final Context context;
    private final LocationManager manager;
    private final Looper looper;
    private final Fix gps = new Fix();
    private final Fix network = new Fix();
    private boolean running;
    /** Whether the listeners were registered with precise access. */
    private boolean precise;

    /** @param looper the looper of the control thread, where the fixes arrive */
    LocationReader(Context context, Looper looper) {
        this.context = context;
        this.looper = looper;
        manager = context.getSystemService(LocationManager.class);
    }

    /**
     * Starts listening, if a location permission is granted. Call it again after the permission changed; otherwise a
     * second call does nothing.
     */
    void start() {
        if (manager == null || !Permissions.hasLocation(context)) return;
        // Android keeps blurring the positions of a listener that was registered with approximate access.
        boolean nowPrecise = Permissions.has(context, Manifest.permission.ACCESS_FINE_LOCATION);
        if (running && precise == nowPrecise) return;
        stop();
        running = true;
        precise = nowPrecise;
        listen(LocationManager.GPS_PROVIDER, gps);
        listen(LocationManager.NETWORK_PROVIDER, network);
    }

    void stop() {
        running = false;
        if (manager == null) return;
        manager.removeUpdates(gps);
        manager.removeUpdates(network);
    }

    /** Adds the GPS fix, else the network fix, and nothing if both are too old. */
    void read(Telemetry.Builder out) {
        Fix best = gps.isFresh() ? gps : network.isFresh() ? network : null;
        if (best != null) out.setLocation(toProto(best.location));
    }

    /** Asks for a fix every second from one provider. A provider that is missing is only logged. */
    @SuppressLint("MissingPermission")
    private void listen(String provider, Fix fix) {
        try {
            manager.requestLocationUpdates(provider, 1_000, 0, fix, looper);
        } catch (IllegalArgumentException | SecurityException e) {
            // No such provider, or only approximate location was allowed.
            AppLog.i("location", provider + " is not available: " + e.getMessage());
        }
    }

    /** Leaves out accuracy, speed and altitude if the fix has none. */
    private static Location toProto(android.location.Location fix) {
        Location.Builder out = Location.newBuilder()
                .setLatitude(fix.getLatitude())
                .setLongitude(fix.getLongitude())
                .setFixAtMs(fix.getTime());
        if (fix.hasAccuracy()) out.setAccuracyM(fix.getAccuracy());
        if (fix.hasSpeed()) out.setSpeedMps(fix.getSpeed());
        if (fix.hasAltitude()) out.setAltitudeM(fix.getAltitude());
        return out.build();
    }

    /** The newest fix of one provider. */
    private static final class Fix implements LocationListener {
        android.location.Location location;

        boolean isFresh() {
            return location != null
                    && SystemClock.elapsedRealtimeNanos() - location.getElapsedRealtimeNanos() <= MAX_AGE_MS * 1_000_000;
        }

        @Override
        public void onLocationChanged(@NonNull android.location.Location fix) {
            location = fix;
        }

        // Abstract before Android 11, so leaving them out crashes older phones.
        @Override
        public void onProviderEnabled(@NonNull String provider) {
        }

        @Override
        public void onProviderDisabled(@NonNull String provider) {
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }
    }
}
