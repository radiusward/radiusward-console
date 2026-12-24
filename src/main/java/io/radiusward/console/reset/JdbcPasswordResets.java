/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;

/** Reset links in {@code console_password_resets} (V9). */
public final class JdbcPasswordResets implements PasswordResets {

    private final DataSource db;

    public JdbcPasswordResets(DataSource db) {
        this.db = db;
    }

    @Override
    public void issue(String tokenHash, String name, Instant now, Instant expiresAt, String requestedFrom) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("INSERT INTO console_password_resets"
                        + " (token_hash, name, created_at, expires_at, requested_from) VALUES (?, ?, ?, ?, CAST(? AS inet))")) {
            ps.setString(1, tokenHash);
            ps.setString(2, name);
            ps.setTimestamp(3, Timestamp.from(now));
            ps.setTimestamp(4, Timestamp.from(expiresAt));
            ps.setString(5, requestedFrom);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("storing a reset link: " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<Link> find(String tokenHash) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT r.name, r.created_at, r.expires_at, r.used_at,"
                        + " NOT EXISTS (SELECT 1 FROM console_password_resets n WHERE n.name = r.name AND n.created_at > r.created_at)"
                        + " FROM console_password_resets r WHERE r.token_hash = ?")) {
            ps.setString(1, tokenHash);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Timestamp used = rs.getTimestamp(4);
                return Optional.of(new Link(rs.getString(1), rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(),
                        used == null ? null : used.toInstant(), rs.getBoolean(5)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading a reset link: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean use(String tokenHash, Instant now) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "UPDATE console_password_resets SET used_at = ? WHERE token_hash = ? AND used_at IS NULL")) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setString(2, tokenHash);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("using a reset link: " + e.getMessage(), e);
        }
    }

    @Override
    public int countSince(String name, Instant since) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT count(*) FROM console_password_resets WHERE name = ? AND created_at >= ?")) {
            ps.setString(1, name);
            ps.setTimestamp(2, Timestamp.from(since));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("counting reset links: " + e.getMessage(), e);
        }
    }

    @Override
    public int purgeBefore(Instant cutoff) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("DELETE FROM console_password_resets WHERE created_at < ?")) {
            ps.setTimestamp(1, Timestamp.from(cutoff));
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("purging reset links: " + e.getMessage(), e);
        }
    }
}
