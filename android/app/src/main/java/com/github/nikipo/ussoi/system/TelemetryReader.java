package com.github.nikipo.ussoi.system;

import android.content.Context;
import android.os.Looper;

import com.github.nikipo.ussoi.logging.AppLog;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import ussoi.v1.Telemetry;

/** Collects one telemetry message. A value that cannot be read is left out. Control thread only. */
public final class TelemetryReader {

    private final PowerReader power;
    private final RadioReader radio;
    private final LocationReader location;
    private final TrafficMeter traffic = new TrafficMeter();
    private final Set<String> reported = new HashSet<>();

    /** @param slowReads for readings that would hold up the control thread */
    public TelemetryReader(Context context, Looper looper, Executor slowReads) {
        power = new PowerReader(context);
        radio = new RadioReader(context, slowReads);
        location = new LocationReader(context, looper);
    }

    /** May be called again after a location permission was granted. */
    public void start() {
        location.start();
    }

    public void stop() {
        location.stop();
    }

    public Telemetry read() {
        Telemetry.Builder out = Telemetry.newBuilder().setSentAtMs(System.currentTimeMillis());
        add("power", power::read, out);
        add("radio", radio::read, out);
        add("traffic", traffic::read, out);
        add("location", location::read, out);
        return out.build();
    }

    /** Phone makers' system services sometimes throw; that must not cost the other values. */
    private void add(String part, Consumer<Telemetry.Builder> reader, Telemetry.Builder out) {
        try {
            reader.accept(out);
        } catch (RuntimeException e) {
            if (reported.add(part)) AppLog.e("telemetry", part + " cannot be read", e);
        }
    }
}
