/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;

/** {@code console_setup} in PostgreSQL. */
public final class JdbcSetupTokens implements SetupTokens {

    private final DataSource db;

    public JdbcSetupTokens(DataSource db) {
        this.db = db;
    }

    @Override
    public Optional<Pending> pending(Instant now) {
        String sql = "SELECT made_by, created_at FROM console_setup WHERE used_at IS NULL AND expires_at > ?"
                + " ORDER BY created_at DESC LIMIT 1";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Pending(rs.getString(1), rs.getTimestamp(2).toInstant())) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading the setup token: " + e.getMessage(), e);
        }
    }

    @Override
    public void replace(String hash, String madeBy, Instant now, Instant expiresAt) {
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement del = c.prepareStatement("DELETE FROM console_setup");
                    PreparedStatement ins = c.prepareStatement(
                            "INSERT INTO console_setup (token_hash, made_by, created_at, expires_at) VALUES (?, ?, ?, ?)")) {
                del.executeUpdate();
                ins.setString(1, hash);
                ins.setString(2, madeBy);
                ins.setTimestamp(3, Timestamp.from(now));
                ins.setTimestamp(4, Timestamp.from(expiresAt));
                ins.executeUpdate();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("storing the setup token: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean valid(String hash, Instant now) {
        return count("SELECT count(*) FROM console_setup WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?", hash, now) == 1;
    }

    @Override
    public boolean use(String hash, Instant now) {
        String sql = "UPDATE console_setup SET used_at = ? WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setString(2, hash);
            ps.setTimestamp(3, Timestamp.from(now));
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("using the setup token: " + e.getMessage(), e);
        }
    }

    private int count(String sql, String hash, Instant now) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, hash);
            ps.setTimestamp(2, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("checking the setup token: " + e.getMessage(), e);
        }
    }
}
