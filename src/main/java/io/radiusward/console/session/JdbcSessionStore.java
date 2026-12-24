/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Sessions in PostgreSQL ({@code db/console_sessions.sql}), seen by every replica. A session is read together with its
 * operator's current row: a removed, disabled or deleted operator's sessions end at once, a changed role applies at
 * the next request. The last use is written at most once a minute per session.
 */
public final class JdbcSessionStore implements SessionStore {

    static final Duration TOUCH = Duration.ofMinutes(1);

    private final DataSource db;
    private final java.util.function.Supplier<Duration> idle;
    private final java.util.function.Supplier<Duration> maxAge;

    /** Session lengths read at each use, so a change in Settings applies to every session at once. */
    public JdbcSessionStore(DataSource db, java.util.function.Supplier<Duration> idle, java.util.function.Supplier<Duration> maxAge) {
        this.db = db;
        this.idle = idle;
        this.maxAge = maxAge;
    }

    public JdbcSessionStore(DataSource db, Duration idle, Duration maxAge) {
        this.db = db;
        this.idle = () -> idle;
        this.maxAge = () -> maxAge;
    }

    @Override
    public void create(String idHash, String name, Instant now, String address, String userAgent, Stage stage) {
        update("INSERT INTO console_sessions (id_hash, name, created_at, last_seen_at, address, user_agent, stage)"
                        + " VALUES (?, ?, ?, ?, CAST(? AS inet), ?, ?)",
                idHash, name, ts(now), ts(now), address, userAgent == null ? null : shorten(userAgent), stage.column());
    }

    @Override
    public Optional<Session> find(String idHash, Instant now) {
        String sql = "SELECT s.name, u.role, s.last_seen_at, s.stage, s.step_up_at, (u.totp_secret IS NOT NULL OR u.sso_subject IS NOT NULL) FROM console_sessions s"
                + " JOIN console_users u ON u.name = s.name"
                + " WHERE s.id_hash = ? AND s.last_seen_at > ? AND s.created_at > ? AND u.status = 'active'";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, idHash);
            ps.setTimestamp(2, ts(now.minus(idle.get())));
            ps.setTimestamp(3, ts(now.minus(maxAge.get())));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Stage stage = Stage.of(rs.getString(4));
                Timestamp stepUp = rs.getTimestamp(5);
                Session session = new Session(rs.getString(1), SessionStore.roles(rs.getString(2), stage), stage,
                        stepUp == null ? null : stepUp.toInstant(), rs.getString(2), rs.getBoolean(6));
                if (rs.getTimestamp(3).toInstant().isBefore(now.minus(TOUCH))) {
                    try (PreparedStatement touch =
                            c.prepareStatement("UPDATE console_sessions SET last_seen_at = ? WHERE id_hash = ?")) {
                        touch.setTimestamp(1, ts(now));
                        touch.setString(2, idHash);
                        touch.executeUpdate();
                    }
                }
                return Optional.of(session);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading console session: " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(String idHash) {
        update("DELETE FROM console_sessions WHERE id_hash = ?", idHash);
    }

    @Override
    public int deleteAllOf(String name) {
        return update("DELETE FROM console_sessions WHERE name = ?", name);
    }

    @Override
    public int purge(Instant now) {
        return update("DELETE FROM console_sessions WHERE last_seen_at <= ? OR created_at <= ?",
                ts(now.minus(idle.get())), ts(now.minus(maxAge.get())));
    }

    private int update(String sql, Object... args) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("console sessions: " + e.getMessage(), e);
        }
    }

    @Override
    public java.util.List<Info> listOf(String name, Instant now) {
        String sql = "SELECT id_hash, created_at, last_seen_at, host(address), user_agent FROM console_sessions"
                + " WHERE name = ? AND last_seen_at > ? AND created_at > ? ORDER BY last_seen_at DESC";
        java.util.List<Info> out = new java.util.ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setTimestamp(2, ts(now.minus(idle.get())));
            ps.setTimestamp(3, ts(now.minus(maxAge.get())));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Info(SessionStore.handle(rs.getString(1)), rs.getTimestamp(2).toInstant(),
                            rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getString(5)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("listing sessions: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public java.util.Map<String, Integer> counts(Instant now) {
        String sql = "SELECT name, count(*) FROM console_sessions WHERE last_seen_at > ? AND created_at > ? GROUP BY name";
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, ts(now.minus(idle.get())));
            ps.setTimestamp(2, ts(now.minus(maxAge.get())));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString(1), rs.getInt(2));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("counting sessions: " + e.getMessage(), e);
        }
        return out;
    }

    @Override
    public boolean deleteOne(String name, String id) {
        if (id == null || id.length() != 16 || !id.matches("[0-9a-f]{16}")) {
            return false;
        }
        return update("DELETE FROM console_sessions WHERE name = ? AND left(id_hash, 16) = ?", name, id) > 0;
    }

    @Override
    public int deleteAllExcept(String name, String keep) {
        return update("DELETE FROM console_sessions WHERE name = ? AND id_hash <> ?", name, keep);
    }

    @Override
    public void markStepUp(String idHash, Instant now) {
        update("UPDATE console_sessions SET step_up_at = ? WHERE id_hash = ?", ts(now), idHash);
    }

    private static String shorten(String userAgent) {
        return userAgent.length() <= 512 ? userAgent : userAgent.substring(0, 512);
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }
}
