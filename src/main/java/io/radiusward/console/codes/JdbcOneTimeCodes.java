/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;

/** One-time codes in {@code console_users} and {@code console_recovery_codes} (PostgreSQL). */
public final class JdbcOneTimeCodes implements OneTimeCodes {

    private final DataSource db;

    public JdbcOneTimeCodes(DataSource db) {
        this.db = db;
    }

    @Override
    public Optional<Enrollment> find(String name) {
        String sql = "SELECT totp_secret, totp_key_id, totp_last_step, totp_set_up_at FROM console_users"
                + " WHERE name = ? AND totp_secret IS NOT NULL";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long last = rs.getLong(3);
                return Optional.of(new Enrollment(rs.getBytes(1), rs.getString(2), rs.wasNull() ? null : last,
                        rs.getTimestamp(4).toInstant()));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading a one-time code: " + e.getMessage(), e);
        }
    }

    @Override
    public Set<String> enrolled() {
        Set<String> out = new HashSet<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT name FROM console_users WHERE totp_secret IS NOT NULL");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("listing one-time codes: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public void set(String name, byte[] sealedSecret, String keyId, long firstStep, Instant now, List<String> recoveryHashes) {
        update("UPDATE console_users SET totp_secret = ?, totp_key_id = ?, totp_last_step = ?, totp_set_up_at = ? WHERE name = ?",
                sealedSecret, keyId, firstStep, Timestamp.from(now), name);
        replaceRecovery(name, recoveryHashes);
    }

    @Override
    public void clear(String name) {
        update("UPDATE console_users SET totp_secret = NULL, totp_key_id = NULL, totp_last_step = NULL, totp_set_up_at = NULL"
                + " WHERE name = ?", name);
        update("DELETE FROM console_recovery_codes WHERE name = ?", name);
    }

    @Override
    public boolean useStep(String name, long step) {
        return update("UPDATE console_users SET totp_last_step = ? WHERE name = ? AND totp_secret IS NOT NULL"
                + " AND (totp_last_step IS NULL OR totp_last_step < ?)", step, name, step) == 1;
    }

    @Override
    public boolean useRecovery(String name, String hash, Instant now) {
        return update("UPDATE console_recovery_codes SET used_at = ? WHERE name = ? AND code_hash = ? AND used_at IS NULL",
                Timestamp.from(now), name, hash) == 1;
    }

    @Override
    public int recoveryLeft(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT count(*) FROM console_recovery_codes WHERE name = ? AND used_at IS NULL")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("counting recovery codes: " + e.getMessage(), e);
        }
    }

    @Override
    public void replaceRecovery(String name, List<String> hashes) {
        update("DELETE FROM console_recovery_codes WHERE name = ?", name);
        for (String h : hashes) {
            update("INSERT INTO console_recovery_codes (name, code_hash) VALUES (?, ?)", name, h);
        }
    }

    private int update(String sql, Object... args) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("one-time codes: " + e.getMessage(), e);
        }
    }
}
