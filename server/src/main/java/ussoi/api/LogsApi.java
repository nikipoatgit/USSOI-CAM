package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.TelemetryLog;
import ussoi.db.TelemetryLog.Reading;
import ussoi.http.ApiException;
import ussoi.http.Call;
import ussoi.http.Reply;
import ussoi.http.Routes;
import ussoi.v1.Location;
import ussoi.v1.Telemetry;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * What was logged about one phone. For admins only, because it shows where the phone was and who used it.
 * Each call names a phone and a time from {@code from} up to, but without, {@code to}, in ms since 1970.
 */
public final class LogsApi {
    /** The most entries in one answer. The browser asks again for more. */
    private static final int MAX_READINGS = 5_000;
    /** The most readings one part of a path is made from. */
    private static final int PATH_READINGS = 20_000;
    private static final int MAX_COMMANDS = 1_000;
    private static final int GRAPH_POINTS = 300;

    /** The phone and the time that a call asks for. */
    private record Span(String deviceId, long from, long to) {}

    private final TelemetryLog telemetry;
    private final EventLog events;

    public LogsApi(TelemetryLog telemetry, EventLog events) {
        this.telemetry = telemetry;
        this.events = events;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/logs/graph", Role.ADMIN, call -> {
            Span span = span(call);
            return telemetry.sample(span.deviceId, span.from, span.to, GRAPH_POINTS).thenApply(LogsApi::readings);
        });
        routes.secured("/api/admin/logs/telemetry", Role.ADMIN, call -> {
            Span span = span(call);
            return telemetry.read(span.deviceId, span.from, span.to, MAX_READINGS).thenApply(LogsApi::readings);
        });
        routes.secured("/api/admin/logs/path", Role.ADMIN, call -> {
            Span span = span(call);
            return telemetry.path(span.deviceId, span.from, span.to, PATH_READINGS).thenApply(LogsApi::path);
        });
        routes.secured("/api/admin/logs/commands", Role.ADMIN, this::commands);
    }

    /** Reads and checks the phone and the time of a call. */
    private static Span span(Call call) {
        JsonNode from = call.body().path("from");
        JsonNode to = call.body().path("to");
        if (!from.isIntegralNumber() || !to.isIntegralNumber() || from.asLong() < 0 || to.asLong() <= from.asLong()) {
            throw new ApiException(400, "The end must be after the start.");
        }
        return new Span(call.text("deviceId", Call.MAX_NAME), from.asLong(), to.asLong());
    }

    /** Answers with the commands, newest first. The optional field {@code beforeId} asks for the ones before it. */
    private CompletableFuture<Reply> commands(Call call) {
        Span span = span(call);
        long beforeId = call.body().path("beforeId").asLong(Long.MAX_VALUE);
        return events.commands(span.deviceId, span.from, span.to, beforeId, MAX_COMMANDS).thenApply(all -> {
            ArrayNode result = Reply.array();
            for (EventLog.Command c : all) {
                result.addObject().put("id", c.id()).put("at", c.at()).put("userId", c.userId()).put("command", c.command())
                        .put("detail", c.detail()).put("result", c.result());
            }
            return Reply.of(result);
        });
    }

    /**
     * Writes each place as {@code [at, fixAt, latitude, longitude, accuracyM, speedMps]}. Lists instead of named
     * fields, because a day can have 40,000 places.
     */
    private static Reply path(TelemetryLog.Path path) {
        ObjectNode result = Reply.object().put("next", path.next()).put("more", path.more()).put("now", System.currentTimeMillis());
        ArrayNode places = result.putArray("places");
        for (TelemetryLog.Place p : path.places()) {
            places.addArray().add(p.at()).add(p.fixAt()).add(rounded(p.latitude(), 1_000_000)).add(rounded(p.longitude(), 1_000_000))
                    .add(p.accuracyM() == null ? null : rounded(p.accuracyM(), 10))
                    .add(p.speedMps() == null ? null : rounded(p.speedMps(), 100));
        }
        return Reply.of(result);
    }

    /** Writes readings with named fields. Values the phone did not know are left out. */
    private static Reply readings(List<Reading> readings) {
        ArrayNode result = Reply.array();
        for (Reading r : readings) {
            Telemetry t = r.telemetry();
            ObjectNode o = result.addObject().put("at", r.at());
            if (t.hasBatteryPercent()) o.put("batteryPercent", t.getBatteryPercent());
            if (t.hasBatteryTempC()) o.put("batteryTempC", rounded(t.getBatteryTempC(), 10));
            if (t.hasBatteryCurrentMa()) o.put("batteryCurrentMa", t.getBatteryCurrentMa());
            if (t.hasThermalStatus()) o.put("thermalStatus", t.getThermalStatus());
            if (!t.getNetworkLabel().isEmpty()) o.put("network", t.getNetworkLabel());
            if (t.hasWifiDbm()) o.put("wifiDbm", t.getWifiDbm());
            if (t.hasCellDbm()) o.put("cellDbm", t.getCellDbm());
            o.put("uploadBytesPerS", Integer.toUnsignedLong(t.getUploadBytesPerS()));
            o.put("downloadBytesPerS", Integer.toUnsignedLong(t.getDownloadBytesPerS()));
            o.put("sessionBytes", t.getSessionBytes());
            if (t.hasLocation()) {
                Location l = t.getLocation();
                o.put("latitude", l.getLatitude()).put("longitude", l.getLongitude());
                if (l.hasAccuracyM()) o.put("accuracyM", rounded(l.getAccuracyM(), 10));
                if (l.hasSpeedMps()) o.put("speedMps", rounded(l.getSpeedMps(), 100));
                if (l.hasAltitudeM()) o.put("altitudeM", rounded(l.getAltitudeM(), 10));
            }
        }
        return Reply.of(result);
    }

    /**
     * Rounds to a fraction, so that the answer stays short.
     *
     * @param parts 10 for one decimal, 100 for two
     */
    private static double rounded(double value, int parts) {
        return (double) Math.round(value * parts) / parts;
    }
}
