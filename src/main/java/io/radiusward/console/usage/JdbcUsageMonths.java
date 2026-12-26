/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;

/** The month sums in the console's own PostgreSQL ({@code usage_month}, {@code usage_month_summed}). */
public final class JdbcUsageMonths implements UsageMonths {

    private final DataSource db;

    public JdbcUsageMonths(DataSource db) {
        this.db = db;
    }

    @Override
    public Map<LocalDate, Instant> summed() {
        Map<LocalDate, Instant> out = new TreeMap<>();
        try (Connection c = db.getConnection();
                PreparedStatement st = c.prepareStatement("SELECT month, summed_at FROM usage_month_summed");
                ResultSet r = st.executeQuery()) {
            while (r.next()) {
                out.put(r.getDate(1).toLocalDate(), r.getTimestamp(2).toInstant());
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading the summed months: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public List<Row> read(LocalDate from, LocalDate to, String virtualServer, String nameHolds) {
        StringBuilder sql = new StringBuilder("SELECT user_name, virtual_server, sum(sessions), sum(seconds),"
                + " sum(output_octets), sum(input_octets) FROM usage_month WHERE month >= ? AND month < ?");
        boolean vs = virtualServer != null && !virtualServer.isEmpty();
        boolean name = nameHolds != null && !nameHolds.isEmpty();
        if (vs) {
            sql.append(" AND virtual_server = ?");
        }
        if (name) {
            sql.append(" AND user_name ILIKE ?");
        }
        sql.append(" GROUP BY user_name, virtual_server");
        List<Row> out = new ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement st = c.prepareStatement(sql.toString())) {
            int i = 1;
            st.setObject(i++, from);
            st.setObject(i++, to);
            if (vs) {
                st.setString(i++, virtualServer);
            }
            if (name) {
                st.setString(i, "%" + nameHolds.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            }
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Row(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5),
                            r.getLong(6)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading the month sums: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public void store(LocalDate month, List<Row> rows, Instant at) {
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ins = c.prepareStatement("INSERT INTO usage_month (month, virtual_server,"
                            + " user_name, sessions, seconds, output_octets, input_octets) VALUES (?, ?, ?, ?, ?, ?, ?)"
                            + " ON CONFLICT (month, virtual_server, user_name) DO UPDATE SET sessions = EXCLUDED.sessions,"
                            + " seconds = EXCLUDED.seconds, output_octets = EXCLUDED.output_octets,"
                            + " input_octets = EXCLUDED.input_octets WHERE EXCLUDED.sessions >= usage_month.sessions");
                    PreparedStatement done = c.prepareStatement("INSERT INTO usage_month_summed (month, summed_at,"
                            + " users) VALUES (?, ?, (SELECT count(*) FROM usage_month WHERE month = ?)) ON CONFLICT (month) DO UPDATE SET summed_at = EXCLUDED.summed_at,"
                            + " users = EXCLUDED.users")) {
                int n = 0;
                for (Row r : rows) {
                    ins.setObject(1, month);
                    ins.setString(2, r.virtualServer());
                    ins.setString(3, r.user());
                    ins.setLong(4, r.sessions());
                    ins.setLong(5, r.seconds());
                    ins.setLong(6, r.down());
                    ins.setLong(7, r.up());
                    ins.addBatch();
                    if (++n % 5_000 == 0) {
                        ins.executeBatch();
                    }
                }
                ins.executeBatch();
                done.setObject(1, month);
                done.setTimestamp(2, Timestamp.from(at));
                done.setObject(3, month);
                done.executeUpdate();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("storing " + month + "'s use: " + e.getMessage(), e);
        }
    }
}
