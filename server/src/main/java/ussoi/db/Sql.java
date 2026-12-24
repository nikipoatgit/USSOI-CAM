package ussoi.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Small helpers so stores contain only SQL and mapping. Call them only in {@link Database.Work}, on the database
 * thread. The arguments fill the {@code ?} of the statement in order.
 */
final class Sql {
    /** The number of the phone with the id that is the argument here, see device_numbers. */
    static final String DEVICE_NR = "(SELECT nr FROM device_numbers WHERE device_id=?)";

    /** Makes an object from the current row. It must not move the result set. */
    @FunctionalInterface
    interface Row<T> {
        T map(ResultSet rs) throws SQLException;
    }

    /**
     * Runs a statement that changes rows.
     *
     * @return how many rows it changed
     */
    static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args)) {
            return ps.executeUpdate();
        }
    }

    /** Runs a query and maps every row. */
    static <T> List<T> list(Connection c, Row<T> row, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql, args); ResultSet rs = ps.executeQuery()) {
            List<T> result = new ArrayList<>();
            while (rs.next()) result.add(row.map(rs));
            return result;
        }
    }

    /**
     * Gives the first row, empty if there is none. The query should return few rows, because all are read. A row must
     * not map to {@code null}.
     */
    static <T> Optional<T> one(Connection c, Row<T> row, String sql, Object... args) throws SQLException {
        return list(c, row, sql, args).stream().findFirst();
    }

    private static PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        try {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        } catch (SQLException e) {
            ps.close();
            throw e;
        }
    }

    private Sql() {}
}
