/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Accounting's Usage per user tab, read from the PostgreSQL sink ({@code accounting_session}) and, for the months that
 * are over, from the console's kept sums. Read-only.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class UserUsage {

    static final int PAGE = 100;

    @Inject
    AccountingDatabase db;

    /** The orders of Usage per user: most data, longest online, most sessions, by name. */
    static final java.util.Map<String, String> USAGE_ORDERS = java.util.Map.of( // over the columns both queries name
            "data", "down + up DESC",
            "online", "sec DESC",
            "sessions", "n DESC",
            "down", "down DESC",
            "up", "up DESC",
            "user", "user_name");

    /**
     * A month (yyyy-MM, else this one), or {@code custom}: the days {@code fromDay} to {@code toDay}, both included; a
     * virtual server, a user and a group.
     */
    public record UsageFilter(String month, String vs, String q, String group, java.time.LocalDate fromDay,
            java.time.LocalDate toDay, String sort, int page) {

        public UsageFilter(String month, String vs, String q, String group, java.time.LocalDate fromDay,
                java.time.LocalDate toDay) {
            this(month, vs, q, group, fromDay, toDay, "data", 0);
        }

        public UsageFilter {
            sort = sort != null && USAGE_ORDERS.containsKey(sort) ? sort : "data";
            page = Math.max(0, Math.min(page, 10_000));
            vs = vs == null ? "" : vs.trim();
            q = q == null ? "" : q.trim();
            group = group == null ? "" : group.trim();
            if (!"custom".equals(month)) {
                try {
                    month = month == null || month.isBlank() ? "" : YearMonth.parse(month.trim()).toString();
                } catch (RuntimeException e) {
                    month = "";
                }
            }
        }

        public UsageFilter(String month, String vs, String q) {
            this(month, vs, q, "", null, null);
        }

        public boolean custom() {
            return "custom".equals(month);
        }

        YearMonth yearMonth(ZoneId zone) {
            return month.isEmpty() || custom() ? YearMonth.now(zone) : YearMonth.parse(month);
        }

        /** Where the period starts. */
        Instant from(ZoneId zone) {
            if (custom()) {
                return (fromDay != null ? fromDay : YearMonth.now(zone).atDay(1)).atStartOfDay(zone).toInstant();
            }
            return yearMonth(zone).atDay(1).atStartOfDay(zone).toInstant();
        }

        /** Where it ends, not included. */
        Instant to(ZoneId zone) {
            if (custom()) {
                return (toDay != null ? toDay : java.time.LocalDate.now(zone)).plusDays(1).atStartOfDay(zone).toInstant();
            }
            return yearMonth(zone).plusMonths(1).atDay(1).atStartOfDay(zone).toInstant();
        }
    }

    /**
     * One user's sums over the sessions of a period: how many, how long online, data each way; {@code groups} of their
     * latest accepted login in the period, from the authentication log ({@code null} when it does not say).
     */
    public record Usage(String user, String virtualServer, long sessions, long seconds, long down, long up,
            String groups) {

        public Usage(String user, String virtualServer, long sessions, long seconds, long down, long up) {
            this(user, virtualServer, sessions, seconds, down, up, null);
        }

        public String groupsText() {
            return groups == null ? null : groups.replace(",", ", ");
        }

        public String onlineText() {
            long h = seconds / 3600;
            return h > 0 ? io.radiusward.console.Numbers.grouped(h) + " h " + String.format(Locale.ROOT, "%02d", seconds % 3600 / 60) + " m"
                    : Sessions.duration(Duration.ofSeconds(seconds));
        }

        public String downText() {
            return Sessions.bytes(down);
        }

        public String upText() {
            return Sessions.bytes(up);
        }
    }

    /**
     * {@code groups}: the groups seen in the period's accepted logins, for the filter; empty without them. {@code
     * total}: every user of the period with the filters, summed; {@code null} when it was not counted.
     */
    public record UsagePage(List<Usage> users, boolean more, boolean off, String problem, List<String> groups,
            Totals total) {

        public UsagePage(List<Usage> users, boolean more, boolean off, String problem) {
            this(users, more, off, problem, List.of(), null);
        }

        public UsagePage(List<Usage> users, boolean more, boolean off, String problem, List<String> groups) {
            this(users, more, off, problem, groups, null);
        }
    }

    /** The period's sums over every user the filters keep, not only the page shown. */
    public record Totals(long users, long sessions, long seconds, long down, long up) {

        public Usage asRow() {
            return new Usage("", "", sessions, seconds, down, up);
        }
    }

    private static Totals totalsOf(List<Usage> rows) {
        return new Totals(rows.size(), rows.stream().mapToLong(Usage::sessions).sum(),
                rows.stream().mapToLong(Usage::seconds).sum(), rows.stream().mapToLong(Usage::down).sum(),
                rows.stream().mapToLong(Usage::up).sum());
    }

    /** The sums of every row {@code usage} would give, without a limit: one query. */
    static Totals usageTotals(Connection c, UsageFilter f, ZoneId zone, boolean groups) throws SQLException {
        return usageTotals(c, f, zone, groups, null);
    }

    static Totals usageTotals(Connection c, UsageFilter f, ZoneId zone, boolean groups, Cached summed)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT count(*), coalesce(sum(n), 0), coalesce(sum(sec), 0),"
                + " coalesce(sum(down), 0), coalesce(sum(up), 0) FROM ("
                + usageGrouped(f, zone, groups, args, false, summed)
                + ") t (n, sec, down, up)")) {
            st.setQueryTimeout(20);
            SqlArgs.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                return new Totals(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5));
            }
        }
    }

    public UsagePage usage(UsageFilter f, ZoneId zone, int limit) {
        if (!db.available()) {
            return new UsagePage(List.of(), false, true, null);
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "accounting_session")) {
                return new UsagePage(List.of(), false, false, "No sessions yet: the PostgreSQL sink creates"
                        + " accounting_session when the cluster first exports accounting.");
            }
            boolean groups = TacacsLog.exists(c, "auth_log") && LoginColumns.of(c).decided();
            if (!groups && !f.group().isEmpty()) {
                return new UsagePage(List.of(), false, false, "Groups come from the authentication log in PostgreSQL"
                        + " (auth.log.sql.url on the RADIUS servers), from RADIUS servers that record them.");
            }
            // the console's sums of the finished months it has (UsageMonthsJob): a month is one row per user
            Cached summed = cachedFor(f, zone);
            List<Usage> rows = usage(c, f, zone, limit + 1, groups, summed);
            boolean more = rows.size() > limit;
            rows = more ? List.copyOf(rows.subList(0, limit)) : rows;
            return new UsagePage(groups ? withGroups(c, rows, f.from(zone), f.to(zone)) : rows, more, false, null,
                    groups ? groupsSeen(c, f.from(zone), f.to(zone)) : List.of(),
                    f.page() == 0 && !more ? totalsOf(rows) : usageTotals(c, f, zone, groups, summed));
        } catch (SQLException e) {
            db.failed("usage", e);
            return new UsagePage(List.of(), false, false, Sessions.problem(e));
        }
    }

    /**
     * Each user's sums over the sessions in the month: those that started in it, ended or still open; a session is
     * counted whole in the month it started.
     */
    static List<Usage> usage(Connection c, UsageFilter f, ZoneId zone, int limit) throws SQLException {
        return usage(c, f, zone, limit, false);
    }

    /** The grouped query of a period's users, without order or limit; its values go in {@code args}. */
    private static String usageGrouped(UsageFilter f, ZoneId zone, boolean groups, List<Object> args, boolean names) {
        return usageGrouped(f, zone, groups, args, names, null);
    }

    /** The widest time zone offset (UTC+14): how far a viewer's period may start from a UTC month's start. */
    private static final Duration WIDEST_OFFSET = Duration.ofHours(14);

    /** The last UTC month that starts at {@code at} or before it. */
    static Instant utcMonthAtOrBefore(Instant at) {
        return at.atZone(java.time.ZoneOffset.UTC).withDayOfMonth(1).truncatedTo(java.time.temporal.ChronoUnit.DAYS)
                .toInstant();
    }

    /** The first UTC month that starts at {@code at} or after it. */
    static Instant utcMonthAtOrAfter(Instant at) {
        java.time.ZonedDateTime z = at.atZone(java.time.ZoneOffset.UTC);
        java.time.ZonedDateTime start = z.withDayOfMonth(1).truncatedTo(java.time.temporal.ChronoUnit.DAYS);
        return (start.toInstant().equals(at) ? start : start.plusMonths(1)).toInstant();
    }

    /** The console's sums of the finished months in a period: which months, and their use per user added up. */
    public record Cached(java.util.Set<java.time.LocalDate> months, List<io.radiusward.console.usage.UsageMonths.Row> rows) {}

    @Inject
    io.radiusward.console.usage.UsageMonths usageMonths;

    /** The cached months of the period's whole UTC months, with their use; {@code null} when none is cached. */
    Cached cachedFor(UsageFilter f, ZoneId zone) {
        return cachedFor(usageMonths, f, zone);
    }

    static Cached cachedFor(io.radiusward.console.usage.UsageMonths usageMonths, UsageFilter f, ZoneId zone) {
        Instant monthsFrom = utcMonthAtOrAfter(f.from(zone).minus(WIDEST_OFFSET));
        Instant monthsTo = utcMonthAtOrBefore(f.to(zone).plus(WIDEST_OFFSET));
        if (!monthsFrom.isBefore(monthsTo) || usageMonths == null) {
            return null;
        }
        java.time.LocalDate from = monthsFrom.atZone(java.time.ZoneOffset.UTC).toLocalDate();
        java.time.LocalDate to = monthsTo.atZone(java.time.ZoneOffset.UTC).toLocalDate();
        java.util.Set<java.time.LocalDate> months = new java.util.TreeSet<>();
        try {
            usageMonths.summed().keySet().stream().filter(m -> !m.isBefore(from) && m.isBefore(to)).forEach(months::add);
            return months.isEmpty() ? null : new Cached(months, usageMonths.read(from, to, f.vs(), f.q()));
        } catch (RuntimeException e) {
            return null; // the console's own database cannot be read: the sessions alone answer
        }
    }

    /**
     * The period's use per user from the console's month sums ({@link io.radiusward.console.usage.UsageMonthsJob}):
     * the UTC months nearest the viewer's period, from the sums where a month is summed (sent with the query as
     * arrays) and from the sessions where it is not yet, and the hours at each end where the months and the period
     * differ, added where the period goes beyond the months and taken away where they go beyond it. The same columns
     * as the query over the sessions; {@code null} when the period holds no whole UTC month.
     */
    static String usageSummed(UsageFilter f, ZoneId zone, List<Object> args, boolean names, Cached cached) {
        Instant from = f.from(zone);
        Instant to = f.to(zone);
        Instant monthsFrom = utcMonthAtOrAfter(from.minus(WIDEST_OFFSET));
        Instant monthsTo = utcMonthAtOrBefore(to.plus(WIDEST_OFFSET)); // both within 14 hours of the period's ends
        if (!monthsFrom.isBefore(monthsTo)) {
            return null;
        }
        String only = (f.vs().isEmpty() ? "" : " AND virtual_server = ?") + (f.q().isEmpty() ? "" : " AND user_name ILIKE ?");
        String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<io.radiusward.console.usage.UsageMonths.Row> rows = cached.rows();
        StringBuilder parts = new StringBuilder("SELECT * FROM unnest(?::text[], ?::text[], ?::bigint[], ?::bigint[],"
                + " ?::bigint[], ?::bigint[]) AS c (user_name, virtual_server, n, sec, down, up)");
        args.add(new SqlArgs.SqlArray("text", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::user).toList()));
        args.add(new SqlArgs.SqlArray("text", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::virtualServer)
                .toList()));
        args.add(new SqlArgs.SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::sessions)
                .toList()));
        args.add(new SqlArgs.SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::seconds)
                .toList()));
        args.add(new SqlArgs.SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::down).toList()));
        args.add(new SqlArgs.SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::up).toList()));
        // the months not summed yet (this one, mostly): from their sessions
        for (Instant m = monthsFrom; m.isBefore(monthsTo);
                m = m.atZone(java.time.ZoneOffset.UTC).plusMonths(1).toInstant()) {
            if (!cached.months().contains(m.atZone(java.time.ZoneOffset.UTC).toLocalDate())) {
                edge(parts, m, m.atZone(java.time.ZoneOffset.UTC).plusMonths(1).toInstant(), +1, only, f, like, args);
            }
        }
        // the ends: + where the period is outside the months, - where the months are outside the period
        edge(parts, from, monthsFrom, +1, only, f, like, args);
        edge(parts, monthsFrom, from, -1, only, f, like, args);
        edge(parts, monthsTo, to, +1, only, f, like, args);
        edge(parts, to, monthsTo, -1, only, f, like, args);
        return "SELECT " + (names ? "user_name, virtual_server, " : "") + "sum(n), sum(sec), sum(down), sum(up) FROM ("
                + parts + ") u GROUP BY user_name, virtual_server HAVING sum(n) <> 0";
    }

    private static void onlyArgs(UsageFilter f, String like, List<Object> args) {
        if (!f.vs().isEmpty()) {
            args.add(f.vs());
        }
        if (!f.q().isEmpty()) {
            args.add(like);
        }
    }

    /** The sessions that started in [{@code from}, {@code to}), with {@code sign}; nothing when it is empty. */
    private static void edge(StringBuilder parts, Instant from, Instant to, int sign, String only, UsageFilter f,
            String like, List<Object> args) {
        if (!from.isBefore(to)) {
            return;
        }
        String s = sign < 0 ? "-" : "";
        parts.append(" UNION ALL SELECT user_name, coalesce(virtual_server, 'default'), ").append(sign)
                .append(", ").append(s).append("coalesce(session_seconds, extract(epoch FROM coalesce(stopped_at,"
                        + " last_received_at) - started_at)::bigint), ").append(s).append("output_octets, ").append(s)
                .append("input_octets FROM accounting_session WHERE started_at >= ? AND started_at < ?"
                        + " AND user_name IS NOT NULL").append(only);
        args.add(Timestamp.from(from));
        args.add(Timestamp.from(to));
        onlyArgs(f, like, args);
    }

    private static String usageGrouped(UsageFilter f, ZoneId zone, boolean groups, List<Object> args, boolean names,
            Cached summed) {
        if (summed != null && (!groups || f.group().isEmpty())) {
            List<Object> own = new ArrayList<>();
            String sql = usageSummed(f, zone, own, names, summed);
            if (sql != null) {
                args.addAll(own);
                return sql;
            }
        }
        Instant from = f.from(zone);
        Instant to = f.to(zone);
        StringBuilder sql = new StringBuilder("SELECT " + (names ? "user_name, virtual_server, " : "") + "count(*),"
                + " coalesce(sum(coalesce(session_seconds, extract(epoch FROM coalesce(stopped_at, last_received_at)"
                + " - started_at)::bigint)), 0), coalesce(sum(output_octets), 0), coalesce(sum(input_octets), 0)"
                + " FROM accounting_session WHERE started_at >= ? AND started_at < ? AND user_name IS NOT NULL");
        args.add(Timestamp.from(from));
        args.add(Timestamp.from(to));
        if (!f.vs().isEmpty()) {
            sql.append(" AND virtual_server = ?");
            args.add(f.vs());
        }
        if (!f.q().isEmpty()) {
            sql.append(" AND user_name ILIKE ?");
            args.add("%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (groups && !f.group().isEmpty()) { // in that group at an accepted login in the period
            sql.append(" AND EXISTS (SELECT 1 FROM auth_log a WHERE a.username = accounting_session.user_name"
                    + " AND a.virtual_server = accounting_session.virtual_server AND a.reply = 'Access-Accept'"
                    + " AND a.authdate >= ? AND a.authdate < ? AND ? = ANY (string_to_array(a.groups, ',')))");
            args.add(Timestamp.from(from));
            args.add(Timestamp.from(to));
            args.add(f.group());
        }
        sql.append(" GROUP BY user_name, virtual_server");
        return sql.toString();
    }

    static List<Usage> usage(Connection c, UsageFilter f, ZoneId zone, int limit, boolean groups) throws SQLException {
        return usage(c, f, zone, limit, groups, null);
    }

    /** {@code summed}: the console's month sums where they answer, else ({@code null}) from the sessions alone. */
    static List<Usage> usage(Connection c, UsageFilter f, ZoneId zone, int limit, boolean groups, Cached summed)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT * FROM (" + usageGrouped(f, zone, groups, args, true, summed)
                + ") g (user_name, virtual_server, n, sec, down, up)");
        sql.append(" ORDER BY " + USAGE_ORDERS.get(f.sort()) // a fixed order, not input
                + ", user_name, virtual_server LIMIT ? OFFSET ?");
        args.add(limit);
        args.add((long) f.page() * PAGE);
        List<Usage> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql.toString())) {
            st.setQueryTimeout(20);
            SqlArgs.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Usage(r.getString(1), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5),
                            r.getLong(6)));
                }
            }
        }
        return out;
    }

    /** Each row with the groups of its user's latest accepted login in the period. */
    static List<Usage> withGroups(Connection c, List<Usage> rows, Instant from, Instant to) throws SQLException {
        if (rows.isEmpty()) {
            return rows;
        }
        Map<String, String> found = new java.util.HashMap<>();
        try (PreparedStatement st = c.prepareStatement("SELECT DISTINCT ON (username, virtual_server) username,"
                + " virtual_server, groups FROM auth_log WHERE reply = 'Access-Accept' AND groups IS NOT NULL"
                + " AND groups <> '' AND authdate >= ? AND authdate < ? AND username = ANY (?)"
                + " ORDER BY username, virtual_server, authdate DESC")) {
            st.setQueryTimeout(20);
            st.setTimestamp(1, Timestamp.from(from));
            st.setTimestamp(2, Timestamp.from(to));
            st.setArray(3, c.createArrayOf("text", rows.stream().map(Usage::user).distinct().toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    found.put(r.getString(1) + "\u0000" + r.getString(2), r.getString(3));
                }
            }
        }
        List<Usage> out = new ArrayList<>(rows.size());
        for (Usage u : rows) {
            out.add(new Usage(u.user(), u.virtualServer(), u.sessions(), u.seconds(), u.down(), u.up(),
                    found.get(u.user() + "\u0000" + u.virtualServer())));
        }
        return List.copyOf(out);
    }

    /** The groups the period's accepted logins name, for the filter; at most 200. */
    static List<String> groupsSeen(Connection c, Instant from, Instant to) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT DISTINCT g FROM auth_log,"
                + " unnest(string_to_array(groups, ',')) AS g WHERE reply = 'Access-Accept' AND authdate >= ?"
                + " AND authdate < ? AND g <> '' ORDER BY g LIMIT 200")) {
            st.setQueryTimeout(20);
            st.setTimestamp(1, Timestamp.from(from));
            st.setTimestamp(2, Timestamp.from(to));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(r.getString(1));
                }
            }
        }
        return List.copyOf(out);
    }

    /** A user name for an export that must not name anyone: the first 12 hex digits of its SHA-256. */
    static String anonymous(String user) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(user.getBytes(StandardCharsets.UTF_8));
            return "user-" + HexFormat.of().formatHex(h, 0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every JDK has it
        }
    }

    static String usageCsv(List<Usage> rows, boolean anonymise) {
        StringBuilder out = new StringBuilder("user,virtual_server,sessions,seconds_online,bytes_down,bytes_up,groups\r\n");
        for (Usage u : rows) {
            out.append(TacacsCommands.cell(anonymise ? anonymous(u.user()) : u.user())).append(',')
                    .append(TacacsCommands.cell(u.virtualServer())).append(',').append(u.sessions()).append(',')
                    .append(u.seconds()).append(',').append(u.down()).append(',').append(u.up()).append(',')
                    .append(TacacsCommands.cell(u.groups() == null ? "" : u.groups())).append("\r\n");
        }
        return out.toString();
    }
}
