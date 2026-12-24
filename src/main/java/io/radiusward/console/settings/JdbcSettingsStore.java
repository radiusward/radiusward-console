/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;

/** Settings in {@code console_settings} and {@code console_settings_version} (V10). */
public final class JdbcSettingsStore implements SettingsStore {

    private final DataSource db;

    public JdbcSettingsStore(DataSource db) {
        this.db = db;
    }

    @Override
    public Snapshot read() {
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); // rows and version from one moment
            try {
                long version = version(c);
                Map<String, Row> rows = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement(
                                "SELECT key, value, sealed, key_id, updated_at, updated_by FROM console_settings");
                        ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.put(rs.getString(1), new Row(rs.getString(1), rs.getString(2), rs.getBytes(3), rs.getString(4),
                                rs.getTimestamp(5).toInstant(), rs.getString(6)));
                    }
                }
                c.commit();
                return new Snapshot(version, rows);
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading settings: " + e.getMessage(), e);
        }
    }

    @Override
    public long version() {
        try (Connection c = db.getConnection()) {
            return version(c);
        } catch (SQLException e) {
            throw new IllegalStateException("reading the settings version: " + e.getMessage(), e);
        }
    }

    private static long version(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT version FROM console_settings_version WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    @Override
    public long save(long expectedVersion, Map<String, Row> upserts, Set<String> removals, Instant now) {
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                long next;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE console_settings_version SET version = version + 1, changed_at = ? WHERE id = 1 AND version = ?"
                                + " RETURNING version")) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setLong(2, expectedVersion);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            throw new Conflict();
                        }
                        next = rs.getLong(1);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO console_settings"
                        + " (key, value, sealed, key_id, updated_at, updated_by) VALUES (?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, sealed = EXCLUDED.sealed,"
                        + " key_id = EXCLUDED.key_id, updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by")) {
                    for (Row r : upserts.values()) {
                        ps.setString(1, r.key());
                        ps.setString(2, r.value());
                        ps.setBytes(3, r.sealed());
                        ps.setString(4, r.keyId());
                        ps.setTimestamp(5, Timestamp.from(r.updatedAt()));
                        ps.setString(6, r.updatedBy());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM console_settings WHERE key = ?")) {
                    for (String k : removals) {
                        ps.setString(1, k);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                c.commit();
                return next;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("saving settings: " + e.getMessage(), e);
        }
    }
}
