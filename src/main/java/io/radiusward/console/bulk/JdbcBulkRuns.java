/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.bulk;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** Bulk runs in the console's PostgreSQL ({@code bulk_coa_run}, V12). */
public final class JdbcBulkRuns implements BulkRuns {

    private static final String COLUMNS = "id, actor, kind, attributes, filter, virtual_server, total, sent, ack, nak,"
            + " no_answer, gone, state, started_at, updated_at, finished_at, note";

    private final DataSource db;

    public JdbcBulkRuns(DataSource db) {
        this.db = db;
    }

    @Override
    public void save(BulkRun r) {
        try (Connection c = db.getConnection();
                PreparedStatement st = c.prepareStatement("INSERT INTO bulk_coa_run (" + COLUMNS + ") VALUES (?, ?, ?,"
                        + " ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET sent = EXCLUDED.sent,"
                        + " ack = EXCLUDED.ack, nak = EXCLUDED.nak, no_answer = EXCLUDED.no_answer, gone ="
                        + " EXCLUDED.gone, state = EXCLUDED.state, updated_at = EXCLUDED.updated_at, finished_at ="
                        + " EXCLUDED.finished_at, note = EXCLUDED.note")) {
            st.setString(1, r.id());
            st.setString(2, r.actor());
            st.setString(3, r.kind());
            st.setString(4, r.attributes());
            st.setString(5, r.filter());
            st.setString(6, r.virtualServer());
            st.setInt(7, r.total());
            st.setInt(8, r.sent());
            st.setInt(9, r.ack());
            st.setInt(10, r.nak());
            st.setInt(11, r.noAnswer());
            st.setInt(12, r.gone());
            st.setString(13, r.state());
            st.setTimestamp(14, Timestamp.from(r.startedAt()));
            st.setTimestamp(15, Timestamp.from(r.updatedAt()));
            st.setTimestamp(16, r.finishedAt() == null ? null : Timestamp.from(r.finishedAt()));
            st.setString(17, r.note());
            st.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("bulk run " + r.id() + " not saved: " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<BulkRun> find(String id) {
        List<BulkRun> found = query("SELECT " + COLUMNS + " FROM bulk_coa_run WHERE id = ?", id, 1);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.getFirst());
    }

    @Override
    public List<BulkRun> recent(int limit) {
        return query("SELECT " + COLUMNS + " FROM bulk_coa_run ORDER BY started_at DESC LIMIT ?", null, limit);
    }

    private List<BulkRun> query(String sql, String id, int limit) {
        try (Connection c = db.getConnection();
                PreparedStatement st = c.prepareStatement(sql)) {
            if (id != null) {
                st.setString(1, id);
            } else {
                st.setInt(1, limit);
            }
            List<BulkRun> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    Timestamp finished = r.getTimestamp(16);
                    out.add(new BulkRun(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                            r.getString(6), r.getInt(7), r.getInt(8), r.getInt(9), r.getInt(10), r.getInt(11),
                            r.getInt(12), r.getString(13), r.getTimestamp(14).toInstant(),
                            r.getTimestamp(15).toInstant(), finished == null ? null : finished.toInstant(),
                            r.getString(17)));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("bulk runs not read: " + e.getMessage(), e);
        }
    }
}
