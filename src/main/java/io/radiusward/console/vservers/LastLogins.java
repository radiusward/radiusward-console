/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * When each of many users was last let in and last refused, from the authentication log, on the virtual servers that
 * ask their store. Names are compared without case, as people type them.
 */
@ApplicationScoped
public class LastLogins {

    @Inject
    AccountingDatabase db;

    /** A user's last accepted login and last refused one; either may be {@code null}. */
    public record Last(Instant accepted, String nas, Instant refused, String refusedNas, String reason) {

        public String acceptedText() {
            return accepted == null ? "" : Times.dayTime(accepted);
        }

        public String refusedText() {
            return refused == null ? "" : Times.dayTime(refused);
        }

        /** Its newest try was refused. */
        public boolean refusedSince() {
            return refused != null && (accepted == null || refused.isAfter(accepted));
        }
    }

    /**
     * @param known whether the log could be read: without it nobody is said never to have logged in
     * @param since when the log begins
     */
    public record Found(Map<String, Last> byName, boolean known, Instant since) {

        static final Found UNKNOWN = new Found(Map.of(), false, null);

        public Last of(String name) {
            return byName.get(name.toLowerCase(Locale.ROOT));
        }

        /** Known never to have been let in. */
        public boolean never(String name) {
            Last l = of(name);
            return known && (l == null || l.accepted() == null);
        }

        public String sinceText() {
            return since == null ? "" : Times.dayTime(since);
        }
    }

    /** Of a directory user's two names, the one used last: {@code c.dupont} and {@code c.dupont@example.org}. */
    static Last newer(Last a, Last b) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        return latest(b).isAfter(latest(a)) ? b : a;
    }

    private static Instant latest(Last l) {
        return l.accepted() != null ? l.accepted() : l.refused();
    }

    public Found of(Collection<String> names, List<String> virtualServers) {
        if (!db.available()) {
            return Found.UNKNOWN;
        }
        try (Connection c = db.connection()) {
            return read(c, names, virtualServers);
        } catch (SQLException e) {
            db.failed("LastLogins.of", e);
            return Found.UNKNOWN;
        }
    }

    static Found read(Connection c, Collection<String> names, List<String> virtualServers) throws SQLException {
        LoginLog.Columns cols = LoginLog.columns(c);
        Map<String, Last> out = new HashMap<>();
        String sql = "SELECT DISTINCT ON (u, reply) lower(username) AS u, reply, authdate, nas, reason FROM auth_log"
                + " WHERE reply IN ('Access-Accept', 'Access-Reject') AND " + cols.logins()
                + " AND virtual_server = ANY(?) AND lower(username) = ANY(?) ORDER BY u, reply, authdate DESC";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setArray(1, c.createArrayOf("text", virtualServers.toArray()));
            st.setArray(2, c.createArrayOf("text", names.stream().map(n -> n.toLowerCase(Locale.ROOT)).toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    Instant at = r.getTimestamp(3).toInstant();
                    Last l = r.getString(2).equals("Access-Accept")
                            ? new Last(at, r.getString(4), null, null, null)
                            : new Last(null, null, at, r.getString(4), r.getString(5));
                    out.merge(r.getString(1), l, (a, b) -> new Last(a.accepted(), a.nas(), b.refused(), b.refusedNas(),
                            b.reason())); // Access-Accept sorts before Access-Reject
                }
            }
        }
        try (PreparedStatement st = c.prepareStatement("SELECT min(authdate) FROM auth_log");
                ResultSet r = st.executeQuery()) {
            r.next();
            return new Found(Map.copyOf(out), true, r.getTimestamp(1) == null ? null : r.getTimestamp(1).toInstant());
        }
    }
}
