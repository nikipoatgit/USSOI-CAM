package ussoi.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ussoi.auth.Role;
import ussoi.db.EventLog;
import ussoi.db.TelemetryLog;
import ussoi.db.TelemetryLog.Reading;
import ussoi.http.ApiException;
import ussoi.http.ApiRequest;
import ussoi.http.ApiResponse;
import ussoi.http.Routes;
import ussoi.v1.Location;
import ussoi.v1.Telemetry;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * What was logged about one phone. For admins only, because it shows where the phone was and who used it.
 * Each request names a phone and a time from {@code from} up to, but without, {@code to}, in ms since 1970.
 */
public final class LogsApi {
    /** The most entries in one answer. The browser asks again for more. */
    private static final int MAX_READINGS = 5_000;
    /** The most readings one part of a path is made from. */
    private static final int LOCATION_READINGS = 20_000;
    private static final int MAX_COMMANDS = 1_000;
    private static final int SAMPLES = 300;
    private static final int MAX_ACTIVITY = 100;

    /** The phone and the time that a request asks for. */
    private record Span(String deviceId, long from, long to) {}

    private final TelemetryLog telemetry;
    private final EventLog events;

    public LogsApi(TelemetryLog telemetry, EventLog events) {
        this.telemetry = telemetry;
        this.events = events;
    }

    /** Adds the paths of this class to the table. Called once at the start. */
    public void register(Routes routes) {
        routes.secured("/api/admin/telemetry/samples", Role.ADMIN, request -> {
            Span span = span(request);
            return telemetry.sample(span.deviceId, span.from, span.to, SAMPLES).thenApply(LogsApi::readings);
        });
        routes.secured("/api/admin/telemetry/list", Role.ADMIN, request -> {
            Span span = span(request);
            return telemetry.read(span.deviceId, span.from, span.to, MAX_READINGS).thenApply(LogsApi::readings);
        });
        routes.secured("/api/admin/telemetry/locations", Role.ADMIN, request -> {
            Span span = span(request);
            return telemetry.locations(span.deviceId, span.from, span.to, LOCATION_READINGS)
                    .thenApply(LogsApi::locations);
        });
        routes.secured("/api/admin/commands/list", Role.ADMIN, this::commands);
        routes.secured("/api/admin/activity/list", Role.ADMIN, this::activity);
    }

    /** Answers with what users did, newest first. The optional fields are {@code userId} and {@code beforeId}. */
    private CompletableFuture<ApiResponse> activity(ApiRequest request) {
        String userId = request.body().path("userId").asText("");
        long beforeId = request.body().path("beforeId").asLong(Long.MAX_VALUE);
        return events.activity(userId.isEmpty() ? null : userId, beforeId, MAX_ACTIVITY).thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            for (EventLog.Activity a : all) {
                result.addObject().put("id", a.id()).put("timestamp", a.timestamp()).put("userId", a.userId())
                        .put("component", a.component()).put("message", a.message()).put("detail", a.detail())
                        .put("deviceName", a.deviceName()).put("result", a.result());
            }
            return ApiResponse.of(result);
        });
    }

    /** Reads and checks the phone and the time of a request. */
    private static Span span(ApiRequest request) {
        JsonNode from = request.body().path("from");
        JsonNode to = request.body().path("to");
        if (!from.isIntegralNumber() || !to.isIntegralNumber() || from.asLong() < 0 || to.asLong() <= from.asLong()) {
            throw new ApiException(400, "The end must be after the start.");
        }
        return new Span(request.text("deviceId", ApiRequest.MAX_NAME), from.asLong(), to.asLong());
    }

    /** Answers with the commands, newest first. The optional field {@code beforeId} asks for the ones before it. */
    private CompletableFuture<ApiResponse> commands(ApiRequest request) {
        Span span = span(request);
        long beforeId = request.body().path("beforeId").asLong(Long.MAX_VALUE);
        return events.commands(span.deviceId, span.from, span.to, beforeId, MAX_COMMANDS).thenApply(all -> {
            ArrayNode result = ApiResponse.array();
            for (EventLog.Command c : all) {
                result.addObject().put("id", c.id()).put("timestamp", c.timestamp()).put("userId", c.userId())
                        .put("command", c.command())
                        .put("detail", c.detail()).put("result", c.result());
            }
            return ApiResponse.of(result);
        });
    }

    /**
     * Writes each location as {@code [timestamp, fixAt, latitude, longitude, accuracyM, speedMps]}. Lists instead of
     * named fields, because a day can have 40,000 locations.
     */
    private static ApiResponse locations(TelemetryLog.LocationHistory history) {
        ObjectNode result = ApiResponse.object().put("nextFrom", history.nextFrom()).put("hasMore", history.hasMore())
                .put("serverTime", System.currentTimeMillis());
        ArrayNode locations = result.putArray("locations");
        for (TelemetryLog.LocationPoint p : history.locations()) {
            locations.addArray().add(p.timestamp()).add(p.fixAt()).add(rounded(p.latitude(), 1_000_000))
                    .add(rounded(p.longitude(), 1_000_000))
                    .add(p.accuracyM() == null ? null : rounded(p.accuracyM(), 10))
                    .add(p.speedMps() == null ? null : rounded(p.speedMps(), 100));
        }
        return ApiResponse.of(result);
    }

    /** Writes readings with named fields. Values the phone did not know are left out. */
    private static ApiResponse readings(List<Reading> readings) {
        ArrayNode result = ApiResponse.array();
        for (Reading r : readings) {
            Telemetry t = r.telemetry();
            ObjectNode o = result.addObject().put("timestamp", r.timestamp());
            if (t.hasBatteryPercent()) o.put("batteryPercent", t.getBatteryPercent());
            if (t.hasBatteryTemperatureC()) o.put("batteryTemperatureC", rounded(t.getBatteryTemperatureC(), 10));
            if (t.hasBatteryCurrentMa()) o.put("batteryCurrentMa", t.getBatteryCurrentMa());
            if (t.hasThermalStatus()) o.put("thermalStatus", t.getThermalStatus());
            if (!t.getNetworkType().isEmpty()) o.put("networkType", t.getNetworkType());
            if (t.hasWifiSignalDbm()) o.put("wifiSignalDbm", t.getWifiSignalDbm());
            if (t.hasCellularSignalDbm()) o.put("cellularSignalDbm", t.getCellularSignalDbm());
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
        return ApiResponse.of(result);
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
