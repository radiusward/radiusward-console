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

/** What the Login log counts beside its rows: the tiles, the strip over time and the summary of the rejects. */
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public final class LoginStatistics {

    private LoginStatistics() {}

    /** The window's counts: logins, how many were rejected, the window before's rejects, the most frequent reason. */
    public record Counts(long logins, long rejected, long rejectedHourBefore, String topReason, long topReasonCount,
            long loginsBefore) {

        public Counts(long logins, long rejected, long rejectedHourBefore, String topReason, long topReasonCount) {
            this(logins, rejected, rejectedHourBefore, topReason, topReasonCount, 0);
        }

        /** The comparison in words: {@code was 38 % the 7 days before}; empty with nothing before to compare. */
        public String wasText(String before) {
            return loginsBefore == 0 ? "" : "was " + Math.round(100.0 * rejectedHourBefore / loginsBefore) + " % " + before;
        }


        public long rejectedPercent() {
            return logins == 0 ? 0 : Math.round(100.0 * rejected / logins);
        }

        /** The rejected share, {@code 12 %}; empty without logins. */
        public String rejectedShare() {
            return logins == 0 ? "" : Math.round(100.0 * rejected / logins) + " %";
        }

        public String acceptedShare() {
            return logins == 0 ? "" : String.format(Locale.ROOT, "%.1f %%", 100.0 * (logins - rejected) / logins);
        }

        /** The change of rejects on the window before, in words; empty when there were none to compare. */
        public String trend() {
            return trend("the hour before");
        }

        public String trend(String before) {
            if (rejectedHourBefore == 0) {
                return "";
            }
            long change = Math.round(100.0 * (rejected - rejectedHourBefore) / rejectedHourBefore);
            return change == 0 ? "as " + before : (change > 0 ? "▲ " : "▼ ") + Math.abs(change) + " % on " + before;
        }
    }

    /** The last hour's counts, of one virtual server when given. */
    static Counts counts(Connection c, LoginColumns cols, Instant now, String vs) throws SQLException {
        return counts(c, cols, now.minus(Duration.ofHours(1)), now, vs);
    }

    /** The counts from {@code since} to {@code until}, its rejects compared with as long a time before. */
    static Counts counts(Connection c, LoginColumns cols, Instant since, Instant until, String vs) throws SQLException {
        return counts(c, cols, new LoginFilter("", vs, "", "", "", "", "hour", null, null, null), since, until);
    }

    /**
     * The counts from {@code since} to {@code until} of the rows {@code f} chooses by search, virtual server, NAS and
     * kind (not by result or reason: the tiles count both), its rejects compared with as long a time before.
     */
    static Counts counts(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until) throws SQLException {
        LoginFilter rows = f.anyResult();
        Duration span = Duration.between(since, until).isNegative() ? Duration.ZERO : Duration.between(since, until);
        long logins;
        long rejected;
        long before;
        long loginsBefore;
        // today with yesterday until this time: the hours just before midnight say nothing about a morning
        Duration back = f.window().equals("today") ? Duration.ofDays(1) : span;
        Timestamp beforeEnd = Timestamp.from(until.minus(back).isAfter(since) ? since : until.minus(back));
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(since), Timestamp.from(since), beforeEnd, beforeEnd));
        String where = LoginWhere.where(cols, rows, since.minus(back), until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FILTER (WHERE authdate >= ?),"
                + " count(*) FILTER (WHERE authdate >= ? AND reply = 'Access-Reject'),"
                + " count(*) FILTER (WHERE authdate < ? AND reply = 'Access-Reject'),"
                + " count(*) FILTER (WHERE authdate < ?) FROM auth_log" + where)) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                logins = r.getLong(1);
                rejected = r.getLong(2);
                before = r.getLong(3);
                loginsBefore = r.getLong(4);
            }
        }
        String top = "";
        long topCount = 0;
        List<Object> topArgs = new ArrayList<>();
        String topWhere = LoginWhere.where(cols, rows, since, until, topArgs);
        try (PreparedStatement st = c.prepareStatement("SELECT reason, count(*) FROM auth_log" + topWhere
                + " AND reply = 'Access-Reject' AND reason IS NOT NULL GROUP BY reason ORDER BY count(*) DESC, reason"
                + " LIMIT 1")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, topArgs);
            try (ResultSet r = st.executeQuery()) {
                if (r.next()) {
                    top = r.getString(1);
                    topCount = r.getLong(2);
                }
            }
        }
        return new Counts(logins, rejected, before, top, topCount, loginsBefore);
    }

    /** One slice of the strip over time: from when, to when, how many accepted and rejected. */
    public record Bar(Instant from, Instant to, long accepted, long rejected) {

        public long total() {
            return accepted + rejected;
        }

        public String fromText() {
            return Times.clockOrDay(from);
        }

        /** What a bar holds, as its label: {@code today 13:49–19:49 · 483 rejected · 418 accepted}. */
        public String label() {
            java.time.ZoneId z = Times.zone();
            java.time.LocalDate day = from.atZone(z).toLocalDate();
            String dayText = day.equals(java.time.LocalDate.now(z)) ? "today"
                    : day.equals(java.time.LocalDate.now(z).minusDays(1)) ? "yesterday"
                    : day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH));
            java.time.format.DateTimeFormatter hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
            return dayText + " " + from.atZone(z).format(hm) + "–" + to.atZone(z).format(hm) + " · "
                    + io.radiusward.console.Numbers.grouped(rejected) + " rejected · "
                    + io.radiusward.console.Numbers.grouped(accepted) + " accepted";
        }
    }

    /** The strip: its bars, oldest first, and the largest bar's total, which a bar's height is measured against. */
    public record Strip(List<Bar> bars, long max) {

        public boolean isEmpty() {
            return max == 0;
        }
    }

    /** How many slices a window is cut into: 5 minutes of the last hour, hours of today, 6 hours of 7 days. */
    static Duration slice(LoginFilter f, Instant since, Instant until) {
        Duration span = Duration.between(since, until);
        return switch (f.window()) {
            case "hour" -> Duration.ofMinutes(5);
            case "today" -> Duration.ofHours(1);
            case "7d" -> Duration.ofHours(6);
            default -> span.dividedBy(24).isZero() ? Duration.ofMinutes(1) : span.dividedBy(24);
        };
    }

    /** The filter's logins over its window, accepted and rejected per slice: one query. */
    static Strip strip(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until) throws SQLException {
        Duration slice = slice(f, since, until);
        int n = (int) Math.max(1, Math.min(200, (Duration.between(since, until).toMillis() + slice.toMillis() - 1)
                / slice.toMillis()));
        long[][] counts = new long[n][2];
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(since)));
        String where = LoginWhere.where(cols, f.anyResult(), since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT floor(extract(epoch FROM authdate - ?) * 1000 / "
                + slice.toMillis() + ")::int, count(*) FILTER (WHERE reply = 'Access-Accept'),"
                + " count(*) FILTER (WHERE reply = 'Access-Reject') FROM auth_log" + where + " GROUP BY 1")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int b = r.getInt(1);
                    if (b >= 0 && b < n) {
                        counts[b][0] = r.getLong(2);
                        counts[b][1] = r.getLong(3);
                    }
                }
            }
        }
        List<Bar> bars = new ArrayList<>(n);
        long max = 0;
        for (int b = 0; b < n; b++) {
            Instant from = since.plus(slice.multipliedBy(b));
            Instant to = from.plus(slice).isAfter(until) ? until : from.plus(slice);
            bars.add(new Bar(from, to, counts[b][0], counts[b][1]));
            max = Math.max(max, counts[b][0] + counts[b][1]);
        }
        return new Strip(List.copyOf(bars), max);
    }

    /** One line of the summary: what, how many rejects, and the filters that list them. */
    public record Top(String label, long count, Map<String, String> filter) {}

    /** The rejects of the rows chosen, by reason, by where (LoginWhere.SSID,
            port or NAS client) and by who: the three largest of each. */
    public record Summary(List<Top> reasons, List<Top> places, List<Top> who) {

        public boolean isEmpty() {
            return reasons.isEmpty();
        }
    }

    static Summary summary(Connection c, LoginColumns cols, LoginFilter f, Instant since,
            Instant until) throws SQLException {
        LoginFilter rejects = new LoginFilter(f.q(), f.vs(), f.nas(), f.kind(), "rejected", f.reason(), f.window(), f.from(),
                f.to(), null, f.why(), f.ssid(), f.user(), false, f.device(), "", 0, f.inGroup(), f.gave());
        List<Top> reasons = new ArrayList<>();
        for (String[] r : top(c, cols, rejects, since, until, "reason, NULL, NULL", "reason IS NOT NULL")) {
            reasons.add(new Top(r[0], Long.parseLong(r[3]), Map.of("result", "rejected", "reason", r[0])));
        }
        List<Top> places = new ArrayList<>();
        // where: the LoginWhere.SSID, else the switch port, else the NAS client: what an engineer walks to
        // grouped by what the line shows: an LoginWhere.SSID once, however many access points and ports carry it
        for (String[] r : top(c, cols, rejects, since, until, cols.where()
                        ? "coalesce('SSID ' || " + LoginWhere.SSID + ", nas_port_id, nas), " + LoginWhere.SSID
                                + ", CASE WHEN " + LoginWhere.SSID
                                + " IS NULL THEN nas_port_id END"
                        : "nas, NULL, NULL", "nas IS NOT NULL")) {
            places.add(new Top(r[0], Long.parseLong(r[3]), r[1] != null
                    ? Map.of("result", "rejected", "ssid", r[1])
                    : r[2] != null ? Map.of("result", "rejected", "q", r[2]) : Map.of("result", "rejected", "nas", r[0])));
        }
        List<Top> who = new ArrayList<>();
        for (String[] r : top(c, cols, rejects, since, until, "username, NULL, NULL",
                "username IS NOT NULL")) {
            who.add(new Top(r[0], Long.parseLong(r[3]), Map.of("result", "rejected", "user", r[0])));
        }
        return new Summary(List.copyOf(reasons), List.copyOf(places), List.copyOf(who));
    }

    /** The three largest groups of {@code columns} (three expressions) among {@code f}'s rows, with their counts. */
    private static List<String[]> top(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until,
            String columns, String also) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT " + columns + ", count(*) FROM auth_log" + where
                + " AND " + also + " GROUP BY 1, 2, 3 ORDER BY 4 DESC, 1 LIMIT 3")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            List<String[]> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new String[] {r.getString(1), r.getString(2), r.getString(3), Long.toString(r.getLong(4))});
                }
            }
            return out;
        }
    }
}
