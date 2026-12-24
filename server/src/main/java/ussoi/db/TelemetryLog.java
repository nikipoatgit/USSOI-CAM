package ussoi.db;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.UnknownFieldSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.v1.Telemetry;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** The telemetry of every phone, as it arrived, unless an admin switched this off. Times are the server's. */
public final class TelemetryLog {
    public record Reading(long at, Telemetry telemetry) {}

    /** A real reading has about 100 bytes. */
    private static final int MAX_BYTES = 1024;
    private static final Logger log = LoggerFactory.getLogger(TelemetryLog.class);

    private final Database db;
    private final SettingsStore settings;

    public TelemetryLog(Database db, SettingsStore settings) {
        this.db = db;
        this.settings = settings;
    }

    public void add(String deviceId, long at, Telemetry telemetry) {
        if (!settings.logs().telemetry()) return;
        UnknownFieldSet none = UnknownFieldSet.getDefaultInstance();
        Telemetry known = telemetry.getUnknownFields().equals(none) ? telemetry : telemetry.toBuilder().setUnknownFields(none).build();
        byte[] reading = known.toByteArray();
        if (reading.length > MAX_BYTES) return;
        // The SELECT makes a reading that arrives while its phone is being removed go nowhere.
        db.call(c -> Sql.update(c, "INSERT OR REPLACE INTO telemetry(device_nr,at,reading)"
                + " SELECT nr,?,? FROM device_numbers WHERE device_id=?", at, reading, deviceId)).whenComplete((n, e) -> {
            if (e != null) log.warn("cannot store telemetry: {}", e.getMessage());
        });
    }

    /** The readings from one time up to, but without, another, oldest first. */
    public CompletableFuture<List<Reading>> read(String deviceId, long from, long to, int limit) {
        return db.call(c -> query(c, deviceId, from, to, limit));
    }

    /** One reading out of each of so many equal parts of the time, for a graph. Parts without any are left out. */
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

    /** One phone after the other, so that others can use the database in between. */
    public void prune() {
        long oldest = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(settings.logs().keepDays());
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
