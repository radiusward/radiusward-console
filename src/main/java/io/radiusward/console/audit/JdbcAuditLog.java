/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;

/** {@code console_audit} in PostgreSQL. A failure to write is an error, so nothing happens unrecorded. */
public final class JdbcAuditLog implements AuditLog {

    /** The text the search box looks in; the same expression as the trigram index console_audit_search (V7). */
    static final String SEARCHED = "(sentence || ' ' || coalesce(actor, '') || ' ' || coalesce(object_id, '') || ' '"
            + " || coalesce(host(actor_address), ''))";

    private static final String COLUMNS = "id, at, actor, host(actor_address), kind, area, object_type, object_id, vserver, sentence";

    private final DataSource db;

    public JdbcAuditLog(DataSource db) {
        this.db = db;
    }

    @Override
    public void record(AuditEntry e) {
        String sql = "INSERT INTO console_audit (at, actor, actor_address, kind, area, object_type, object_id, vserver,"
                + " sentence, details) VALUES (?, ?, CAST(? AS inet), ?, ?, ?, ?, ?, ?, CAST(? AS json))";
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, Timestamp.from(e.at()));
            ps.setString(2, e.actor());
            ps.setString(3, e.actorAddress());
            ps.setString(4, e.kind().column());
            ps.setString(5, e.area());
            ps.setString(6, e.objectType());
            ps.setString(7, e.objectId());
            ps.setString(8, e.vserver());
            ps.setString(9, e.sentence());
            ps.setString(10, e.detailsJson());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException("writing the audit log: " + ex.getMessage(), ex);
        }
    }

    /** The WHERE clause of a query and its parameters, in order. */
    private record Where(String sql, List<Object> params) {}

    private static Where where(Query q, boolean paging) {
        StringBuilder sql = new StringBuilder(" WHERE true");
        List<Object> p = new ArrayList<>();
        if (q.kinds() != null && !q.kinds().isEmpty()) {
            sql.append(" AND kind = ANY (?)");
            p.add(q.kinds().stream().map(AuditEntry.Kind::column).toArray(String[]::new));
        }
        if (q.who() != null && !q.who().isEmpty()) {
            if (Query.FAILED.equals(q.who())) {
                sql.append(" AND actor IS NULL");
            } else {
                sql.append(" AND actor = ?");
                p.add(q.who());
            }
        }
        if (q.area() != null && !q.area().isEmpty()) {
            sql.append(" AND area = ?");
            p.add(q.area());
        }
        if (q.object() != null && !q.object().isEmpty()) {
            sql.append(" AND object_id = ?");
            p.add(q.object());
        }
        if (q.vserver() != null && !q.vserver().isEmpty()) { // a virtual server and everything of it: its NAS clients
            sql.append(" AND vserver = ?");
            p.add(q.vserver());
        }
        if (q.address() != null && !q.address().isEmpty()) {
            sql.append(" AND host(actor_address) = ?");
            p.add(q.address());
        }
        if (q.from() != null) {
            sql.append(" AND at >= ?");
            p.add(Timestamp.from(q.from()));
        }
        if (q.to() != null) {
            sql.append(" AND at < ?");
            p.add(Timestamp.from(q.to()));
        }
        if (q.text() != null && !q.text().isBlank()) {
            List<String> texts = q.texts();
            sql.append(" AND (").append(String.join(" OR ", java.util.Collections.nCopies(texts.size(), SEARCHED + " ILIKE ?")))
                    .append(')');
            texts.forEach(t -> p.add("%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"));
        }
        if (paging && q.beforeId() != null) {
            sql.append(" AND id < ?");
            p.add(q.beforeId());
        }
        return new Where(sql.toString(), p);
    }

    private PreparedStatement prepare(Connection c, String sql, List<Object> params) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        try {
            for (int i = 0; i < params.size(); i++) {
                Object v = params.get(i);
                if (v instanceof String[] array) {
                    ps.setArray(i + 1, c.createArrayOf("text", array));
                } else {
                    ps.setObject(i + 1, v);
                }
            }
            return ps;
        } catch (SQLException | RuntimeException e) {
            try (ps) { // a value it does not take: the caller never gets the statement to close it
                throw e;
            }
        }
    }

    @Override
    public List<Stored> search(Query q) {
        Where w = where(q, true);
        List<Object> params = new ArrayList<>(w.params());
        params.add(q.limit());
        List<Stored> out = new ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = prepare(c, "SELECT " + COLUMNS + " FROM console_audit" + w.sql() + " ORDER BY id DESC LIMIT ?", params);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(stored(rs, Map.of()));
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("reading the audit log: " + ex.getMessage(), ex);
        }
        return out;
    }

    @Override
    public long count(Query q) {
        Where w = where(q, false);
        try (Connection c = db.getConnection();
                PreparedStatement ps = prepare(c, "SELECT count(*) FROM console_audit" + w.sql(), w.params());
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException ex) {
            throw new IllegalStateException("counting the audit log: " + ex.getMessage(), ex);
        }
    }

    @Override
    public long count(Query q, long cap) {
        Where w = where(q, false);
        List<Object> params = new ArrayList<>(w.params());
        params.add(cap);
        try (Connection c = db.getConnection();
                PreparedStatement ps = prepare(c, "SELECT count(*) FROM (SELECT 1 FROM console_audit" + w.sql() + " LIMIT ?) x", params);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        } catch (SQLException ex) {
            throw new IllegalStateException("counting the audit log: " + ex.getMessage(), ex);
        }
    }

    @Override
    public Optional<Stored> get(long id) {
        try (Connection c = db.getConnection()) {
            Map<String, String> details = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT d.key, d.value FROM console_audit, json_each_text(coalesce(details, '{}'::json)) WITH ORDINALITY d"
                            + " WHERE id = ? ORDER BY d.ordinality")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        details.put(rs.getString(1), rs.getString(2) == null ? "" : rs.getString(2));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM console_audit WHERE id = ?")) {
                ps.setLong(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(stored(rs, details)) : Optional.empty();
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("reading an audit entry: " + ex.getMessage(), ex);
        }
    }

    @Override
    public List<String> actors() {
        return strings("SELECT DISTINCT actor FROM console_audit WHERE actor IS NOT NULL ORDER BY actor");
    }

    @Override
    public List<String> areas() {
        return strings("SELECT DISTINCT area FROM console_audit ORDER BY area");
    }

    @Override
    public int purgeBefore(Instant cutoff) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("DELETE FROM console_audit WHERE at < ?")) {
            ps.setTimestamp(1, Timestamp.from(cutoff));
            return ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException("purging the audit log: " + ex.getMessage(), ex);
        }
    }

    @Override
    public long countBefore(Instant cutoff) {
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM console_audit WHERE at < ?")) {
            ps.setTimestamp(1, Timestamp.from(cutoff));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("counting old audit entries: " + ex.getMessage(), ex);
        }
    }

    private List<String> strings(String sql) {
        List<String> out = new ArrayList<>();
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("reading the audit log: " + ex.getMessage(), ex);
        }
        return out;
    }

    private static Stored stored(ResultSet rs, Map<String, String> details) throws SQLException {
        return new Stored(rs.getLong(1), new AuditEntry(
                rs.getTimestamp(2).toInstant(),
                rs.getString(3),
                rs.getString(4),
                AuditEntry.Kind.valueOf(rs.getString(5).toUpperCase(Locale.ROOT).replace('-', '_')),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                details));
    }
}
