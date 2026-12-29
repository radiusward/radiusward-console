/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The rows of the authentication log: logins, repeats grouped, how many there are, and a filter's choices. */
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public final class LoginQueries {

    private LoginQueries() {}

    static List<Login> logins(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until, int limit)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        if (f.before() != null) {
            // older than the last row shown, by its time and then its number (keyset paging)
            where += " AND (authdate, id) < (SELECT authdate, id FROM auth_log WHERE id = ?)";
            args.add(f.before());
        }
        try (PreparedStatement st = c.prepareStatement(cols.select() + where + " ORDER BY authdate DESC, id DESC LIMIT ?")) {
            st.setQueryTimeout(10);
            int i = LoginWhere.bind(st, args);
            st.setInt(i, limit);
            List<Login> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(login(r));
                }
            }
            return out;
        }
    }

    static Login login(ResultSet r) throws SQLException {
        return new Login(r.getLong(1), r.getTimestamp(2).toInstant(), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), r.getString(7), "Access-Accept".equals(r.getString(8)), r.getString(9),
                r.getObject(10) == null ? null : r.getInt(10), r.getString(11), r.getString(12), r.getString(13),
                r.getString(14), r.getString(15), r.getObject(16) == null ? null : r.getBoolean(16), r.getString(17),
                r.getString(18), r.getString(19));
    }

    static long total(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM (SELECT 1 FROM auth_log" + where
                + " LIMIT " + (LoginLog.COUNT_MAX + 1) + ") t")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                return r.getLong(1);
            }
        }
    }

    /** Repeats grouped: one user's (or device's) attempts with one result and reason, the newest of them shown. */
    public record Group(Login latest, long count, Instant first) {

        /** First – last, the date written once: {@code 21 Dec 15:13:00 – 16:59:40}, today's without a date. */
        public String rangeText() {
            java.time.ZoneId z = Times.zone();
            java.time.ZonedDateTime a = first.atZone(z);
            java.time.ZonedDateTime b = latest.at().atZone(z);
            java.time.format.DateTimeFormatter time = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");
            java.time.format.DateTimeFormatter day = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm:ss",
                    Locale.ENGLISH);
            boolean today = a.toLocalDate().equals(java.time.LocalDate.now(z));
            String last = b.toLocalDate().equals(a.toLocalDate()) ? b.format(time) : b.format(day);
            return count == 1 ? (today ? a.format(time) : a.format(day)) : (today ? a.format(time) : a.format(day)) + " – " + last;
        }
    }

    /** How many groups the filter's logins make (up to {@link #LoginLog.COUNT_MAX}). */
    static long groupCount(Connection c, LoginColumns cols, LoginFilter f, Instant since,
            Instant until) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM (SELECT 1 FROM auth_log" + where
                + " GROUP BY username, calling_station_id, reply, reason LIMIT " + (LoginLog.COUNT_MAX + 1) + ") g")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                return r.next() ? r.getLong(1) : -1;
            }
        }
    }

    /** The filter's logins grouped by user, device, result and reason, most repeats (or the newest) first: a page. */
    static List<Group> groups(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until, int limit)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        List<long[]> ids = new ArrayList<>();
        List<Instant> firsts = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT (array_agg(id ORDER BY authdate DESC, id DESC))[1], count(*),"
                + " min(authdate) FROM auth_log" + where
                + " GROUP BY username, calling_station_id, reply, reason ORDER BY "
                + (f.groupSort().equals("last") ? "max(authdate) DESC" : "count(*) DESC, max(authdate) DESC")
                + " LIMIT ? OFFSET ?")) {
            st.setQueryTimeout(10);
            int i = LoginWhere.bind(st, args);
            st.setInt(i++, limit);
            st.setLong(i, (long) f.groupPage() * limit);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    ids.add(new long[] {r.getLong(1), r.getLong(2)});
                    firsts.add(r.getTimestamp(3).toInstant());
                }
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, Login> latest = new java.util.HashMap<>();
        try (PreparedStatement st = c.prepareStatement(cols.select() + " WHERE id = ANY (?)")) {
            st.setQueryTimeout(10);
            st.setArray(1, c.createArrayOf("bigint", ids.stream().map(x -> x[0]).toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    Login l = login(r);
                    latest.put(l.id(), l);
                }
            }
        }
        List<Group> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            Login l = latest.get(ids.get(i)[0]);
            if (l != null) {
                out.add(new Group(l, ids.get(i)[1], firsts.get(i)));
            }
        }
        return out;
    }

    private static boolean hasCommand(List<Login> rows) {
        return rows.stream().anyMatch(l -> l.command() != null);
    }

    /**
     * For each rejected row of the page with a user, how many rejects that user had in the hour up to it: more than
     * one often means an old password saved on a device. One query for the page.
     */
    static Map<Long, Long> repeats(Connection c, List<Login> rows) throws SQLException {
        List<Login> rejected = rows.stream().filter(l -> !l.accepted() && l.user() != null).toList();
        if (rejected.isEmpty()) {
            return Map.of();
        }
        Instant first = rejected.stream().map(Login::at).min(Instant::compareTo).orElseThrow();
        Instant last = rejected.stream().map(Login::at).max(Instant::compareTo).orElseThrow();
        // the page's users' rejects from an hour before its first to its last: one query, by the time index
        Map<String, List<Instant>> byUser = new java.util.HashMap<>(); // by user and command (none for a login)
        try (PreparedStatement st = c.prepareStatement("SELECT username, authdate, " + (hasCommand(rejected)
                        ? "command" : "NULL") + " FROM auth_log WHERE authdate > ?"
                + " AND authdate <= ? AND reply = 'Access-Reject' AND username = ANY (?) LIMIT 100000")) {
            st.setQueryTimeout(10);
            st.setTimestamp(1, Timestamp.from(first.minus(Duration.ofHours(1))));
            st.setTimestamp(2, Timestamp.from(last));
            st.setArray(3, c.createArrayOf("text", rejected.stream().map(Login::user).distinct().toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    byUser.computeIfAbsent(r.getString(1) + "\u0000" + r.getString(3), u -> new ArrayList<>())
                            .add(r.getTimestamp(2).toInstant());
                }
            }
        }
        Map<Long, Long> out = new java.util.HashMap<>();
        for (Login l : rejected) {
            Instant from = l.at().minus(Duration.ofHours(1));
            long n = byUser.getOrDefault(l.user() + "\u0000" + l.command(), List.of()).stream()
                    .filter(t -> t.isAfter(from) && !t.isAfter(l.at()))
                    .count();
            if (n > 1) {
                out.put(l.id(), n);
            }
        }
        return Map.copyOf(out);
    }

    /** The distinct values of {@code column} in the window (of the virtual server chosen), for a filter's choices. */
    static List<String> distinct(Connection c, LoginColumns cols, String column, LoginFilter f, Instant since, Instant until,
            String also) throws SQLException {
        String filter = f.vs().isEmpty() ? "" : " AND virtual_server = ?";
        String rows = f.kind().equals("commands") ? cols.commands() : cols.logins();
        try (PreparedStatement st = c.prepareStatement("SELECT " + column + " FROM auth_log WHERE " + rows
                + " AND authdate >= ? AND authdate < ? AND " + column + " IS NOT NULL AND " + also + filter
                + " GROUP BY " + column + " ORDER BY count(*) DESC LIMIT 30")) {
            st.setQueryTimeout(10);
            st.setTimestamp(1, Timestamp.from(since));
            st.setTimestamp(2, Timestamp.from(until));
            if (!f.vs().isEmpty()) {
                st.setString(3, f.vs());
            }
            List<String> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(r.getString(1));
                }
            }
            return out.stream().sorted().toList();
        }
    }
}
