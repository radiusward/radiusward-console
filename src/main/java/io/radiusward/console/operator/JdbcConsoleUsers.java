/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import io.radiusward.console.password.PasswordHashes;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** {@code console_users} in PostgreSQL ({@code db/migration}). */
public final class JdbcConsoleUsers implements ConsoleUsers {

    private static final Logger LOG = Logger.getLogger(JdbcConsoleUsers.class);

    private final DataSource db;
    private final PasswordHashes hashes;

    public JdbcConsoleUsers(DataSource db, PasswordHashes hashes) {
        this.db = db;
        this.hashes = hashes;
    }

    private static final String SELECT = "SELECT name, full_name, role, status, password_hash, password_temporary, password_expires_at, failed_logins,"
            + " locked_until, last_login_at, created_at, created_by, deleted_at, password_changed_at FROM console_users";

    /** Keeps two first admins from being made at once (pg_advisory_xact_lock key). */
    static final long FIRST_ADMIN_LOCK = 0x7261647761726431L;

    @Override
    public Optional<Account> find(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(SELECT + " WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(account(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading operator: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Account> list() {
        List<Account> out = new ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(SELECT + " ORDER BY name");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(account(rs));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("listing operators: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public boolean anyActiveAdmin() {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT EXISTS (SELECT 1 FROM console_users WHERE role = 'admin' AND status = 'active')");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getBoolean(1);
        } catch (SQLException e) {
            throw new IllegalStateException("looking for an admin: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean createFirstAdmin(NewOperator admin, Instant now) {
        String insert = "INSERT INTO console_users (name, full_name, role, password_hash, password_temporary,"
                + " password_expires_at, created_at, password_changed_at, created_by)"
                + " SELECT ?, ?, 'admin', ?, ?, ?, ?, ?, ?"
                + " WHERE NOT EXISTS (SELECT 1 FROM console_users WHERE role = 'admin' AND status = 'active')"
                + " ON CONFLICT (name) DO NOTHING";
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement lock = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                    lock.setLong(1, FIRST_ADMIN_LOCK);
                    lock.execute();
                }
                int created;
                try (PreparedStatement ps = c.prepareStatement(insert)) {
                    ps.setString(1, admin.name());
                    ps.setString(2, admin.fullName());
                    ps.setString(3, admin.passwordHash());
                    ps.setBoolean(4, admin.temporary());
                    ps.setTimestamp(5, ts(admin.passwordExpiresAt()));
                    ps.setTimestamp(6, ts(now));
                    ps.setTimestamp(7, ts(now));
                    ps.setString(8, admin.createdBy());
                    created = ps.executeUpdate();
                }
                c.commit();
                return created == 1;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("creating the first admin: " + e.getMessage(), e);
        }
    }

    @Override
    public void create(NewOperator o, Instant now) {
        update("INSERT INTO console_users (name, full_name, role, password_hash, password_temporary, password_expires_at,"
                        + " created_at, password_changed_at, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                o.name(), o.fullName(), o.role(), o.passwordHash(), o.temporary(), ts(o.passwordExpiresAt()), ts(now), ts(now),
                o.createdBy());
    }

    @Override
    public void setPassword(String name, String hash, boolean temporary, Instant expiresAt, Instant now) {
        update("UPDATE console_users SET password_hash = ?, password_temporary = ?, password_expires_at = ?,"
                        + " password_changed_at = ?, failed_logins = 0, locked_until = NULL WHERE name = ?",
                hash, temporary, ts(expiresAt), ts(now), name);
    }

    @Override
    public void setStatus(String name, Account.Status status) {
        update("UPDATE console_users SET status = ? WHERE name = ?", status.column(), name);
    }

    @Override
    public void unlock(String name) {
        update("UPDATE console_users SET failed_logins = 0, locked_until = NULL WHERE name = ?", name);
    }

    @Override
    public void updateProfile(String name, String fullName, String role) {
        update("UPDATE console_users SET full_name = ?, role = ? WHERE name = ?", fullName, role, name);
    }

    @Override
    public void markDeleted(String name, String by, Instant now) {
        update("UPDATE console_users SET status = 'deleted', deleted_at = ?, deleted_by = ? WHERE name = ?", ts(now), by, name);
    }

    @Override
    public void restore(String name) {
        update("UPDATE console_users SET status = 'active', deleted_at = NULL, deleted_by = NULL WHERE name = ?", name);
    }

    @Override
    public List<String> purgeDeletedBefore(Instant cutoff) {
        List<String> gone = new ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "DELETE FROM console_users WHERE status = 'deleted' AND deleted_at < ? RETURNING name")) {
            ps.setTimestamp(1, ts(cutoff));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    gone.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("purging deleted operators: " + e.getMessage(), e);
        }
        return gone;
    }

    @Override
    public void lockAdmins() {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            ps.setLong(1, FIRST_ADMIN_LOCK);
            ps.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("holding the admins: " + e.getMessage(), e);
        }
    }

    @Override
    public int countActiveAdmins() {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(
                        "SELECT count(*) FROM console_users WHERE role = 'admin' AND status = 'active'");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException("counting admins: " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<String> ssoSubject(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT sso_subject FROM console_users WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading a sign-on subject: " + e.getMessage(), e);
        }
    }

    @Override
    public void setSsoSubject(String name, String subject) {
        update("UPDATE console_users SET sso_subject = ? WHERE name = ?", subject, name);
    }

    @Override
    public Optional<String> email(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT email FROM console_users WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading an e-mail address: " + e.getMessage(), e);
        }
    }

    @Override
    public void setEmail(String name, String email) {
        update("UPDATE console_users SET email = ? WHERE name = ?", email, name);
    }

    @Override
    public Optional<String> timeZone(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT time_zone FROM console_users WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading a time zone: " + e.getMessage(), e);
        }
    }

    @Override
    public void setTimeZone(String name, String zone) {
        update("UPDATE console_users SET time_zone = ? WHERE name = ?", zone, name);
    }

    private static Account account(ResultSet rs) throws SQLException {
        return new Account(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                Account.Status.of(rs.getString(4)),
                rs.getString(5),
                rs.getBoolean(6),
                instant(rs.getTimestamp(7)),
                rs.getInt(8),
                instant(rs.getTimestamp(9)),
                instant(rs.getTimestamp(10)),
                instant(rs.getTimestamp(11)),
                rs.getString(12),
                instant(rs.getTimestamp(13)),
                instant(rs.getTimestamp(14)));
    }

    private void update(String sql, Object... args) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            if (ps.executeUpdate() == 0 && sql.startsWith("UPDATE")) {
                throw new IllegalArgumentException("no operator " + args[args.length - 1]);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("operators: " + e.getMessage(), e);
        }
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    @Override
    public Failures recordFailure(String name, Instant now, int lockAfter, Duration lockFor) {
        // the right-hand sides see the row as it was: a lock that ran out starts the count at 1 again
        String sql = "UPDATE console_users SET"
                + " failed_logins = CASE WHEN locked_until <= ? THEN 1 ELSE failed_logins + 1 END,"
                + " locked_until = CASE"
                + "   WHEN (CASE WHEN locked_until <= ? THEN 1 ELSE failed_logins + 1 END) >= ? THEN ?"
                + "   WHEN locked_until <= ? THEN NULL ELSE locked_until END"
                + " WHERE name = ? RETURNING failed_logins, locked_until";
        Timestamp t = Timestamp.from(now);
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, t);
            ps.setTimestamp(2, t);
            ps.setInt(3, lockAfter);
            ps.setTimestamp(4, Timestamp.from(now.plus(lockFor)));
            ps.setTimestamp(5, t);
            ps.setString(6, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Failures(0, null);
                }
                Timestamp locked = rs.getTimestamp(2);
                return new Failures(rs.getInt(1), locked == null ? null : locked.toInstant());
            }
        } catch (SQLException e) {
            throw new IllegalStateException("counting a wrong password: " + e.getMessage(), e);
        }
    }

    @Override
    public void clearFailures(String name) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE console_users SET failed_logins = 0 WHERE name = ?"
                        + " AND failed_logins <> 0")) {
            ps.setString(1, name);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("clearing failed logins: " + e.getMessage(), e);
        }
    }

    @Override
    public void recordSuccess(String name, Instant now) {
        String sql = "UPDATE console_users SET failed_logins = 0, locked_until = NULL, last_login_at = ? WHERE name = ?";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setString(2, name);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("recording a login: " + e.getMessage(), e);
        }
    }

    @Override
    public void upgradeHash(String name, String password) {
        try (Connection c = db.getConnection()) {
            String stored;
            try (PreparedStatement ps = c.prepareStatement("SELECT password_hash FROM console_users WHERE name = ?")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return;
                    }
                    stored = rs.getString(1);
                }
            }
            if (!hashes.needsRehash(stored)) {
                return;
            }
            // only if nobody changed the password meanwhile
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE console_users SET password_hash = ? WHERE name = ? AND password_hash = ?")) {
                ps.setString(1, hashes.rehash(password));
                ps.setString(2, name);
                ps.setString(3, stored);
                if (ps.executeUpdate() == 1) {
                    LOG.infof("password hash of %s upgraded to bcrypt cost %d", name, hashes.cost());
                }
            }
        } catch (SQLException | RuntimeException e) {
            LOG.warnf("could not upgrade the password hash of %s: %s", name, e.getMessage());
        }
    }
}
