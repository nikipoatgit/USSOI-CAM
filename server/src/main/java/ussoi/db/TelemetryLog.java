package ussoi.db;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.UnknownFieldSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.v1.Location;
import ussoi.v1.Telemetry;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The telemetry of every phone, as it arrived, unless an admin switched this off.
 * Times are those of the server, in ms since 1970. A range goes from one time up to, but without, another.
 */
public final class TelemetryLog {
    /** One stored message of telemetry and when it arrived. */
    public record Reading(long timestamp, Telemetry telemetry) {}

    /**
     * Where a phone was, and when the server (timestamp) and the phone (fixAt) say so. Unknown accuracy and speed are
     * {@code null}, an unknown fixAt is 0.
     */
    public record LocationPoint(long timestamp, long fixAt, double latitude, double longitude, Float accuracyM,
            Float speedMps) {}

    /**
     * A part of a path. The next part starts at {@code nextFrom}. {@code hasMore} is true if the limit of readings was
     * reached, so that there may be more already.
     */
    public record LocationHistory(List<LocationPoint> locations, long nextFrom, boolean hasMore) {}

    /** Steps shorter than this, in meters, are left out of a path for up to STILL_MS. */
    private static final double STEP_M = 3;
    /** A phone that stays where it is still gets a location in the path this often. */
    private static final long STILL_MS = 30_000;
    /** Larger readings are not stored. A real reading has about 100 bytes. */
    private static final int MAX_BYTES = 1024;
    private static final Logger log = LoggerFactory.getLogger(TelemetryLog.class);

    private final Database db;
    private final SettingsStore settings;

    public TelemetryLog(Database db, SettingsStore settings) {
        this.db = db;
        this.settings = settings;
    }

    /** Stores a reading, without fields that this server does not know. A failure is only logged. */
    public void add(String deviceId, long timestamp, Telemetry telemetry) {
        if (!settings.logSettings().telemetryEnabled()) return;
        UnknownFieldSet none = UnknownFieldSet.getDefaultInstance();
        Telemetry known = telemetry.getUnknownFields().equals(none) ? telemetry : telemetry.toBuilder().setUnknownFields(none).build();
        byte[] reading = known.toByteArray();
        if (reading.length > MAX_BYTES) return;
        // The SELECT makes a reading that arrives while its phone is being removed go nowhere.
        db.call(c -> Sql.update(c, "INSERT OR REPLACE INTO telemetry(device_nr,at,reading)"
                + " SELECT nr,?,? FROM device_numbers WHERE device_id=?",
                timestamp, reading, deviceId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store telemetry: {}", e.getMessage());
        });
    }

    /**
     * Gives the readings from one time up to, but without, another, oldest first.
     *
     * @param limit the most readings to return; for more, ask again from the last time + 1
     */
    public CompletableFuture<List<Reading>> read(String deviceId, long from, long to, int limit) {
        return db.call(c -> query(c, deviceId, from, to, limit));
    }

    /**
     * Gives the first reading out of each of so many equal parts of the time, for a graph. Parts without any are left
     * out.
     */
    public CompletableFuture<List<Reading>> sample(String deviceId, long from, long to, int parts) {
        return db.call(c -> {
            List<Reading> result = new ArrayList<>();
            long length = to - from;
            for (int i = 0; i < parts; i++) {
                result.addAll(query(c, deviceId, from + length * i / parts, from + length * (i + 1) / parts, 1));
            }
            return result;
        });
    }

    /**
     * Gives where the phone was, oldest first. Leaves out what adds nothing to the way.
     *
     * @param limit the most readings to look at, not the most locations
     */
    public CompletableFuture<LocationHistory> locations(String deviceId, long from, long to, int limit) {
        return db.call(c -> {
            List<Reading> readings = query(c, deviceId, from, to, limit);
            long nextFrom = readings.isEmpty() ? from : readings.getLast().timestamp + 1;
            return new LocationHistory(way(readings), nextFrom, readings.size() == limit);
        });
    }

    /**
     * Makes the path from readings, which must be oldest first. It leaves out readings without a location, repeated
     * fixes, and steps shorter than {@link #STEP_M} within {@link #STILL_MS}. The newest location is always in it.
     */
    static List<LocationPoint> way(List<Reading> readings) {
        List<LocationPoint> way = new ArrayList<>();
        long lastFix = 0;
        LocationPoint left = null;  // the newest one left out: a phone that starts to move does so from there
        for (Reading r : readings) {
            if (!r.telemetry.hasLocation()) continue;
            Location l = r.telemetry.getLocation();
            if (l.getFixAtMs() != 0 && l.getFixAtMs() == lastFix) continue;  // the phone repeats a fix until it has a new one
            lastFix = l.getFixAtMs();
            LocationPoint point = new LocationPoint(r.timestamp, l.getFixAtMs(), l.getLatitude(), l.getLongitude(),
                    l.hasAccuracyM() ? l.getAccuracyM() : null, l.hasSpeedMps() ? l.getSpeedMps() : null);
            boolean step = way.isEmpty() || meters(way.getLast(), point) >= STEP_M;
            if (!step && r.timestamp - way.getLast().timestamp < STILL_MS) {
                left = point;
                continue;
            }
            if (step && left != null) way.add(left);
            left = null;
            way.add(point);
        }
        if (left != null) way.add(left);
        return way;
    }

    /** The distance on a flat map, in meters. Good enough for a few meters. */
    private static double meters(LocationPoint a, LocationPoint b) {
        double north = b.latitude - a.latitude;
        double east = (b.longitude - a.longitude) * Math.cos(Math.toRadians(a.latitude));
        return Math.hypot(north, east) * 111_195;
    }

    private static List<Reading> query(Connection c, String deviceId, long from, long to, int limit) throws SQLException {
        return Sql.list(c, rs -> {
            try {
                return new Reading(rs.getLong("at"), Telemetry.parseFrom(rs.getBytes("reading")));
            } catch (InvalidProtocolBufferException e) {
                throw new SQLException("a stored reading is damaged", e);
            }
        }, "SELECT at,reading FROM telemetry WHERE device_nr=" + Sql.DEVICE_NR + " AND at>=? AND at<? ORDER BY at LIMIT ?",
                deviceId, from, to, limit);
    }

    /**
     * Deletes readings that are older than the days set by an admin. It takes one phone after the other, so that others
     * can use the database in between.
     */
    public void prune() {
        long oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(settings.logSettings().retentionDays());
        db.call(c -> Sql.list(c, rs -> rs.getLong(1), "SELECT nr FROM device_numbers")).thenAccept(devices -> {
            for (long device : devices) {
                db.call(c -> Sql.update(c, "DELETE FROM telemetry WHERE device_nr=? AND at<?", device, oldest))
                        .whenComplete((n, e) -> {
                            if (e != null) log.warn("cannot prune telemetry: {}", e.getMessage());
                        });
            }
        });
    }
}
