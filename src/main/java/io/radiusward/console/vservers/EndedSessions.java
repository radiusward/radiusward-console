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
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Accounting's Ended sessions tab, read from the PostgreSQL sink ({@code accounting_session}): the list, its summary and
 * its strip over time. Read-only.
 */
@ApplicationScoped
public class EndedSessions {

    /** Ended sessions a page: as many as Active sessions shows. */
    static final int ENDED_PAGE = 50;

    @Inject
    AccountingDatabase db;

    /**
     * How a session ended, as a filter: by how it was closed ({@code stop}, {@code restart}, {@code idle},
     * {@code operator}), and the quick ones: the carrier lost, ended by an admin. More than a gigabyte is a filter of
     * its own ({@code big}), so it combines with any of them.
     */
    static final java.util.Set<String> HOWS =
            java.util.Set.of("stop", "restart", "idle", "operator", "lost-carrier", "admin", "badly");

    /**
     * Ended sessions to show: by how they ended, of one NAS entry or virtual server, since a time; a page.
     * {@code ssid}: the SSID itself (not a word that a user's name may hold too); {@code sort}: {@code longest} or
     * {@code traffic}, else the newest ended first.
     */
    public record EndedFilter(String q, String how, String nas, String vs, String window, Instant from, Instant to,
            int page, boolean big, String ssid, String sort, String user) {

        public EndedFilter(String q, String how, String nas, String vs, String window, Instant from, Instant to,
                int page, boolean big, String ssid, String sort) {
            this(q, how, nas, vs, window, from, to, page, big, ssid, sort, "");
        }

        public EndedFilter(String q, String how, String nas, String vs, String window, Instant from, Instant to,
                int page) {
            this(q, how, nas, vs, window, from, to, page, false);
        }

        public EndedFilter(String q, String how, String nas, String vs, String window, Instant from, Instant to,
                int page, boolean big) {
            this(q, how, nas, vs, window, from, to, page, big, "", "");
        }

        /** The same sessions, another page or none. */
        EndedFilter withPage(int page) {
            return new EndedFilter(q, how, nas, vs, window, from, to, page, big, ssid, sort, user);
        }

        String orderBy() {
            return switch (sort) {
                case "longest" -> " ORDER BY session_seconds DESC NULLS LAST, stopped_at DESC, session_key";
                case "traffic" -> " ORDER BY input_octets + output_octets DESC, stopped_at DESC, session_key";
                // the end each row shows: its start and its session time as its NAS reported them, else when stored
                default -> " ORDER BY coalesce(started_at + session_seconds * interval '1 second', stopped_at) DESC,"
                        + " session_key";
            };
        }

        public EndedFilter {
            user = user == null ? "" : user.trim();
            ssid = ssid == null ? "" : ssid.trim();
            sort = "longest".equals(sort) || "traffic".equals(sort) ? sort : "";
            q = q == null ? "" : q.trim();
            how = how != null && HOWS.contains(how) ? how : "";
            nas = nas == null ? "" : nas.trim();
            vs = vs == null ? "" : vs.trim();
            window = "7d".equals(window) || "custom".equals(window) ? window : "today";
            page = Math.max(0, page);
        }

        /** Without a custom time. */
        public EndedFilter(String q, String how, String nas, String vs, String window, int page) {
            this(q, how, nas, vs, window, null, null, page);
        }

        /** The period in words, for the page. */
        public String periodText() {
            return switch (window) {
                case "7d" -> "ended in the last 7 days";
                case "custom" -> "ended in the chosen time";
                default -> "ended today";
            };
        }
    }

    /** An ended session; {@code cause} 2 by Accounting-On/Off, 3 by the idle timeout, else by its Stop. */
    public record Ended(String key, String user, String mac, String ip, String nas, String device, String virtualServer,
            Instant started, Instant stopped, Long seconds, long up, long down, int cause, Integer terminateCause,
            String ssid, String nasPortId, boolean onlineNow) {

        public Ended(String key, String user, String mac, String ip, String nas, String device, String virtualServer,
                Instant started, Instant stopped, Long seconds, long up, long down, int cause, Integer terminateCause) {
            this(key, user, mac, ip, nas, device, virtualServer, started, stopped, seconds, up, down, cause,
                    terminateCause, null, null, false);
        }

        public String startedText() {
            return started == null ? "" : Times.clockOrDay(started);
        }

        /** Its end, or for an open one its last update, to the second (the one date rule). */
        public String stoppedText() {
            return Times.clockOrDay(stopped);
        }

        /** From – to in short: {@code 17:45–18:01}, the day added when it is not today. */
        public String fromToText() {
            if (cause == VirtualServerAccounting.IDLE_TIMEOUT && started != null) { // its end is its last record
                return Times.clockOrDay(started).replaceAll(":\\d\\d$", "") + " – last seen "
                        + Times.clockOrDay(stopped).replaceAll(":\\d\\d$", "");
            }
            Instant end = endedAt();
            if (started == null) {
                return "– " + Times.clockOrDay(end);
            }
            java.time.ZoneId z = Times.zone();
            java.time.format.DateTimeFormatter hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
            java.time.LocalDate today = java.time.LocalDate.now(z);
            String from = started.atZone(z).toLocalDate().equals(today) ? started.atZone(z).format(hm)
                    : started.atZone(z).format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH));
            String to = end.atZone(z).toLocalDate().equals(started.atZone(z).toLocalDate()) ? end.atZone(z).format(hm)
                    : end.atZone(z).format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH));
            return from + "–" + to;
        }

        /**
         * When it ended as its NAS said: its start and its Acct-Session-Time when both are known (a Stop's own time;
         * the stored time is when the record arrived, later when it was resent or delayed), else when it was stored.
         */
        public Instant endedAt() {
            return started != null && seconds != null ? started.plusSeconds(seconds) : stopped;
        }

        public String fromTo() {
            return (started == null ? "?" : when(started)) + "–" + (started != null && sameDay(started, endedAt())
                    ? Times.clock(endedAt()).substring(0, 5) : when(endedAt()));
        }

        /** {@code 09:12}, or {@code 22 Dec 23:58} when not today. */
        private static String when(Instant at) {
            java.time.ZoneId zone = Times.zone();
            return at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone)) ? Times.clock(at).substring(0, 5)
                    : Times.dayTime(at).replaceFirst(" \\d{4} ", " ");
        }

        private static boolean sameDay(Instant a, Instant b) {
            java.time.ZoneId zone = Times.zone();
            return a.atZone(zone).toLocalDate().equals(b.atZone(zone).toLocalDate());
        }

        public String timeText() {
            long s = seconds != null ? seconds
                    : started == null ? 0 : Math.max(0, Duration.between(started, stopped).getSeconds());
            return Sessions.duration(Duration.ofSeconds(s));
        }

        public String dataText() {
            return Sessions.bytes(up + down);
        }

        public String howText() {
            return switch (cause) {
                case VirtualServerAccounting.NAS_RESTART -> "NAS restart";
                case VirtualServerAccounting.IDLE_TIMEOUT -> "Stop lost";
                case VirtualServerAccounting.OPERATOR -> "Closed by an operator";
                default -> "Stop";
            };
        }

        /**
         * How much the ending says something went wrong: {@code bad} (the carrier lost, the Stop lost, a port or NAS
         * error, an admin's reset), {@code warn} (the NAS restarted, an operator closed it), else {@code ""} (a user's
         * own end, a session time reached).
         */
        public String tone() {
            if (cause == VirtualServerAccounting.IDLE_TIMEOUT) {
                return "bad";
            }
            if (cause == VirtualServerAccounting.NAS_RESTART || cause == VirtualServerAccounting.OPERATOR) {
                return "warn";
            }
            return terminateCause != null && TerminateCauses.badCause(terminateCause) ? "bad" : "";
        }

        /**
         * The ending in the list's badge: a Stop by the reason the NAS gave (Session-Timeout, Lost-Carrier), "Stop"
         * without one; the other endings with their words, which no Stop says.
         */
        public String badgeText() {
            String detail = howDetail();
            boolean stop = cause != VirtualServerAccounting.NAS_RESTART && cause != VirtualServerAccounting.IDLE_TIMEOUT
                    && cause != VirtualServerAccounting.OPERATOR;
            return stop ? (detail != null ? detail : "Stop") : howText(); // "idle timeout" and the like: below the list
        }

        public String howDetail() {
            return cause == VirtualServerAccounting.IDLE_TIMEOUT ? "idle timeout"
                    : cause == VirtualServerAccounting.OPERATOR ? "its NAS no longer had it"
                    : cause == VirtualServerAccounting.NAS_RESTART || terminateCause == null ? null
                    : TerminateCauses.cause(terminateCause);
        }
    }

    public record EndedPage(List<Ended> sessions, long total, int first, boolean more, boolean off, String problem,
            EndedSummary summary) {

        public EndedPage(List<Ended> sessions, long total, int first, boolean more, boolean off, String problem) {
            this(sessions, total, first, more, off, problem, null);
        }

        public int last() {
            return first + sessions.size() - 1;
        }
    }

    public EndedPage ended(EndedFilter f, ZoneId zone, Map<Integer, String> nasNames, int limit) {
        if (!db.available()) {
            return new EndedPage(List.of(), 0, 0, false, true, null);
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "accounting_session")) {
                return new EndedPage(List.of(), 0, 0, false, false, "No sessions yet: the PostgreSQL sink creates"
                        + " accounting_session when the cluster first exports accounting.");
            }
            List<Object> args = new ArrayList<>();
            boolean connected = Sessions.connected(c);
            String where = endedWhere(f, zone, nasNames, args, connected);
            long total;
            try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_session" + where)) {
                st.setQueryTimeout(10);
                SqlArgs.bind(st, args);
                try (ResultSet r = st.executeQuery()) {
                    r.next();
                    total = r.getLong(1);
                }
            }
            List<Ended> rows =
                    online(c, ended(c, where, args, nasNames, limit, (long) f.page() * limit, connected, f.orderBy()));
            return new EndedPage(rows, total, f.page() * limit + 1, (long) (f.page() + 1) * limit < total, false, null,
                    f.page() == 0 ? endedSummary(c, f, zone, nasNames, connected) : null);
        } catch (SQLException e) {
            db.failed("ended", e);
            return new EndedPage(List.of(), 0, 0, false, false, Sessions.problem(e));
        }
    }

    static String endedWhere(EndedFilter f, ZoneId zone, Map<Integer, String> nasNames, List<Object> args) {
        return endedWhere(f, zone, nasNames, args, false);
    }

    /** {@code connected}: the sink keeps where a session connected (schema version 10): its SSID and port searched. */
    static String endedWhere(EndedFilter f, ZoneId zone, Map<Integer, String> nasNames, List<Object> args,
            boolean connected) {
        if (Sessions.isRange(f.q())) { // an address range: matched as one, as Active sessions does
            String w = endedWhere(new EndedFilter("", f.how(), f.nas(), f.vs(), f.window(), f.from(), f.to(), f.page(),
                            f.big(), f.ssid(), f.sort(), f.user()),
                    zone, nasNames, args, connected);
            args.add(f.q());
            return w + " AND framed_ip <<= ?::inet";
        }
        Instant now = Instant.now();
        Instant midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        Instant since = switch (f.window()) {
            case "7d" -> now.minus(Duration.ofDays(7));
            case "custom" -> f.from() != null ? f.from() : midnight;
            default -> midnight;
        };
        StringBuilder w = new StringBuilder(" WHERE stopped_at >= ?");
        args.add(Timestamp.from(since));
        if ("custom".equals(f.window()) && f.to() != null) {
            w.append(" AND stopped_at < ?");
            args.add(Timestamp.from(f.to()));
        }
        switch (f.how()) {
            case "restart" -> w.append(" AND close_cause = " + VirtualServerAccounting.NAS_RESTART);
            case "idle" -> w.append(" AND close_cause = " + VirtualServerAccounting.IDLE_TIMEOUT);
            case "operator" -> w.append(" AND close_cause = " + VirtualServerAccounting.OPERATOR);
            case "lost-carrier" -> w.append(" AND terminate_cause = 2"); // RFC 2866 Lost-Carrier
            case "badly" -> w.append(" AND " + TerminateCauses.BADLY); // every ending the summary counts as bad
            case "admin" -> w.append(" AND (terminate_cause IN (6, 7) OR close_cause = " // Admin-Reset, Admin-Reboot
                    + VirtualServerAccounting.OPERATOR + ")");
            case "stop" -> w.append(" AND close_cause NOT IN (" + VirtualServerAccounting.NAS_RESTART + ", "
                    + VirtualServerAccounting.IDLE_TIMEOUT + ", " + VirtualServerAccounting.OPERATOR + ")");
            default -> {
                // however it ended
            }
        }
        if (f.big()) {
            w.append(" AND input_octets + output_octets >= 1000000000");
        }
        if (!f.user().isEmpty()) { // one user exactly, not every name that holds the word
            w.append(" AND user_name = ?");
            args.add(f.user());
        }
        if (!f.ssid().isEmpty()) { // the SSID itself, as Active sessions filters it
            w.append(connected ? " AND " + Sessions.SSID_SQL + " = ?" : " AND false");
            if (connected) {
                args.add(f.ssid());
            }
        }
        if (!f.nas().isEmpty()) {
            List<Integer> ids = Sessions.nasIds(f.nas(), nasNames); // a name typed in part: the ones it starts
            w.append(" AND nas_id IN (").append(String.join(", ", java.util.Collections.nCopies(ids.size(), "?")))
                    .append(")");
            args.addAll(ids);
        }
        if (!f.vs().isEmpty()) {
            w.append(" AND virtual_server = ?");
            args.add(f.vs());
        }
        if (!f.q().isEmpty()) {
            String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String mac = f.q().toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
            boolean macLike = mac.length() >= 4 && mac.length() <= 12 && f.q().matches("[0-9A-Fa-f:.\\- ]+");
            w.append(" AND (user_name ILIKE ? OR acct_session_id ILIKE ? OR host(framed_ip) LIKE ?");
            args.add(like);
            args.add(like);
            args.add(like);
            if (connected) { // where it connected: an SSID, a port, as Active sessions searches
                w.append(" OR called_station_id ILIKE ? OR nas_port_id ILIKE ?");
                args.add(like);
                args.add(like);
            }
            if (macLike) {
                w.append(" OR lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) LIKE ?");
                args.add("%" + mac + "%");
            }
            w.append(")");
        }
        return w.toString();
    }

    /** Whether {@code user} has a session open now (another one than an ended session's). */
    public boolean userOnline(String user) {
        if (!db.available() || user == null) {
            return false;
        }
        try (Connection c = db.connection()) {
            return online(c, List.of(new Ended("", user, null, null, "", null, "", null, Instant.EPOCH, null, 0, 0, 0,
                    null))).getFirst().onlineNow();
        } catch (SQLException e) {
            db.failed("userOnline", e);
            return false;
        }
    }

    /** How many of the filter's ended sessions were Stop lost: the status line's count for a chosen time. */
    public long idleCount(EndedFilter f, ZoneId zone, Map<Integer, String> nasNames) {
        if (!db.available()) {
            return 0;
        }
        EndedFilter idle = new EndedFilter(f.q(), "idle", f.nas(), f.vs(), f.window(), f.from(), f.to(), 0, f.big(),
                f.ssid(), "", f.user());
        try (Connection c = db.connection()) {
            List<Object> args = new ArrayList<>();
            String where = endedWhere(idle, zone, nasNames, args, Sessions.connected(c));
            try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_session" + where)) {
                st.setQueryTimeout(10);
                SqlArgs.bind(st, args);
                try (ResultSet r = st.executeQuery()) {
                    return r.next() ? r.getLong(1) : 0;
                }
            }
        } catch (SQLException e) {
            db.failed("idleCount", e);
            return 0;
        }
    }

    /** One session by its key, open or ended, as Ended sessions shows it; {@code null} when it is not there. */
    public Ended endedOne(String key, Map<Integer, String> nasNames) {
        if (!db.available() || key == null || !key.matches("[0-9a-fA-F-]{36}")) {
            return null;
        }
        try (Connection c = db.connection()) {
            boolean connected = Sessions.connected(c);
            List<Ended> one = endedAny(c, " WHERE session_key = ?::uuid", List.of(key), nasNames, connected);
            return one.isEmpty() ? null : one.getFirst();
        } catch (SQLException e) {
            db.failed("endedOne", e);
            return null;
        }
    }

    private static List<Ended> endedAny(Connection c, String where, List<Object> args, Map<Integer, String> nasNames,
            boolean connected) throws SQLException {
        String sql = "SELECT session_key, user_name, calling_station_id, host(framed_ip), nas_id, nas_device,"
                + " virtual_server, started_at, coalesce(stopped_at, last_received_at), session_seconds, input_octets,"
                + " output_octets, close_cause, terminate_cause, " + (connected ? Sessions.SSID_SQL + ", nas_port_id"
                        : "NULL, NULL") + ", stopped_at IS NULL FROM accounting_session" + where;
        List<Ended> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(10);
            SqlArgs.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int nas = r.getInt(5);
                    Timestamp started = r.getTimestamp(8);
                    out.add(new Ended(r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                            nasNames.getOrDefault(nas, "#" + nas), r.getString(6), r.getString(7),
                            started == null ? null : started.toInstant(), r.getTimestamp(9).toInstant(),
                            (Long) r.getObject(10, Long.class), r.getLong(11), r.getLong(12), r.getInt(13),
                            (Integer) r.getObject(14, Integer.class), r.getString(15), r.getString(16), r.getBoolean(17)));
                }
            }
        }
        return out;
    }

    /** The rows with whether each user has a session open now: one query for the page. */
    static List<Ended> online(Connection c, List<Ended> rows) throws SQLException {
        List<String> users = rows.stream().map(Ended::user).filter(java.util.Objects::nonNull).distinct().toList();
        if (users.isEmpty()) {
            return rows;
        }
        java.util.Set<String> online = new java.util.HashSet<>();
        try (PreparedStatement st = c.prepareStatement("SELECT DISTINCT user_name FROM accounting_session"
                + " WHERE stopped_at IS NULL AND user_name = ANY (?)")) {
            st.setQueryTimeout(10);
            st.setArray(1, c.createArrayOf("text", users.toArray()));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    online.add(r.getString(1));
                }
            }
        }
        List<Ended> out = new ArrayList<>(rows.size());
        for (Ended e : rows) {
            out.add(new Ended(e.key(), e.user(), e.mac(), e.ip(), e.nas(), e.device(), e.virtualServer(), e.started(),
                    e.stopped(), e.seconds(), e.up(), e.down(), e.cause(), e.terminateCause(), e.ssid(), e.nasPortId(),
                    e.user() != null && online.contains(e.user())));
        }
        return List.copyOf(out);
    }

    /** One slice of the ended sessions' strip: from, to, how many ended badly and normally. */
    public record EndedBar(Instant from, Instant to, long bad, long normal) {

        public long total() {
            return bad + normal;
        }

        /** {@code 12:00–14:00 · 812 ended badly · 240 ended normally}, the day added when not today. */
        public String label() {
            java.time.ZoneId z = Times.zone();
            java.time.LocalDate day = from.atZone(z).toLocalDate();
            String dayText = day.equals(java.time.LocalDate.now(z)) ? "" : day.equals(java.time.LocalDate.now(z).minusDays(1))
                    ? "yesterday " : day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM ", Locale.ENGLISH));
            java.time.format.DateTimeFormatter hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
            return dayText + from.atZone(z).format(hm) + "–" + to.atZone(z).format(hm) + " · "
                    + io.radiusward.console.Numbers.grouped(bad) + " ended badly · "
                    + io.radiusward.console.Numbers.grouped(normal) + " ended normally";
        }
    }

    /** The filter's ended sessions over its window, per slice (an hour of today, 6 hours of 7 days): one query. */
    public List<EndedBar> endedStrip(EndedFilter f, ZoneId zone, Map<Integer, String> nasNames) {
        if (!db.available()) {
            return List.of();
        }
        Instant now = Instant.now();
        Instant midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        Instant since = switch (f.window()) {
            case "7d" -> now.minus(Duration.ofDays(7));
            case "custom" -> f.from() != null ? f.from() : midnight;
            default -> midnight;
        };
        Instant until = "custom".equals(f.window()) && f.to() != null ? f.to() : now;
        Duration slice = switch (f.window()) {
            case "7d" -> Duration.ofHours(6);
            case "custom" -> Duration.between(since, until).dividedBy(24).isZero() ? Duration.ofMinutes(1)
                    : Duration.between(since, until).dividedBy(24);
            default -> Duration.ofHours(1);
        };
        int n = (int) Math.max(1, Math.min(200, (Duration.between(since, until).toMillis() + slice.toMillis() - 1)
                / slice.toMillis()));
        long[][] counts = new long[n][2];
        try (Connection c = db.connection()) {
            boolean connected = Sessions.connected(c);
            List<Object> args = new ArrayList<>(List.of(Timestamp.from(since)));
            String where = endedWhere(f.withPage(0), zone, nasNames, args, connected);
            try (PreparedStatement st = c.prepareStatement("SELECT floor(extract(epoch FROM stopped_at - ?) * 1000 / "
                    + slice.toMillis() + ")::int, count(*) FILTER (WHERE " + TerminateCauses.BADLY + "), count(*) FILTER (WHERE NOT "
                    + TerminateCauses.BADLY + ") FROM accounting_session" + where + " GROUP BY 1")) {
                st.setQueryTimeout(10);
                SqlArgs.bind(st, args);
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
        } catch (SQLException e) {
            db.failed("endedStrip", e);
            return List.of();
        }
        List<EndedBar> out = new ArrayList<>(n);
        for (int b = 0; b < n; b++) {
            Instant from = since.plus(slice.multipliedBy(b));
            out.add(new EndedBar(from, from.plus(slice).isAfter(until) ? until : from.plus(slice), counts[b][0],
                    counts[b][1]));
        }
        return out;
    }

    /** One line of the ended summary: what, how many, and the filter that lists them. */
    public record EndedTop(String label, long count, Map<String, String> filter) {}

    /** The sessions that ended badly: how, where (SSID, port or NAS client) and who, top three each. */
    public record EndedSummary(List<EndedTop> how, List<EndedTop> where, List<EndedTop> who) {

        public boolean isEmpty() {
            return how.isEmpty();
        }
    }

    static EndedSummary endedSummary(Connection c, EndedFilter f, ZoneId zone, Map<Integer, String> nasNames,
            boolean connected) throws SQLException {
        EndedFilter any = f.withPage(0);
        List<EndedTop> how = new ArrayList<>();
        for (Object[] r : endedTop(c, any, zone, nasNames, connected, "close_cause, terminate_cause")) {
            int cause = ((Number) r[0]).intValue();
            Integer term = r[1] == null ? null : ((Number) r[1]).intValue();
            Ended e = new Ended("", null, null, null, "", null, "", null, Instant.EPOCH, null, 0, 0, cause, term);
            String label = cause == VirtualServerAccounting.IDLE_TIMEOUT ? "Stop lost"
                    : cause == VirtualServerAccounting.NAS_RESTART ? "NAS restart"
                    : cause == VirtualServerAccounting.OPERATOR ? "Closed by an operator" : e.badgeText();
            String chip = cause == VirtualServerAccounting.IDLE_TIMEOUT ? "idle"
                    : cause == VirtualServerAccounting.NAS_RESTART ? "restart"
                    : cause == VirtualServerAccounting.OPERATOR ? "operator"
                    : term != null && term == 2 ? "lost-carrier" : term != null && (term == 6 || term == 7) ? "admin" : null;
            if (how.stream().noneMatch(t -> t.label().equals(label))) {
                how.add(new EndedTop(label, (Long) r[2], chip == null ? Map.of() : Map.of("how", chip)));
            }
        }
        List<EndedTop> where = new ArrayList<>();
        // grouped by what the line shows: an SSID once, however many NAS clients carry it
        for (Object[] r : endedTop(c, any, zone, nasNames, connected, connected
                ? "coalesce('SSID ' || " + Sessions.SSID_SQL + ", nas_port_id), CASE WHEN coalesce(" + Sessions.SSID_SQL
                        + ", nas_port_id) IS NULL THEN nas_id END"
                : "NULL::text, nas_id")) {
            String nas = r[1] == null ? "" : nasNames.getOrDefault(((Number) r[1]).intValue(), "#" + r[1]);
            String label = r[0] != null ? (String) r[0] : nas;
            where.add(new EndedTop(label, (Long) r[2], label.startsWith("SSID ") ? Map.of("ssid", label.substring(5))
                    : r[0] != null ? Map.of("q", label) : Map.of("nas", nas)));
        }
        List<EndedTop> who = new ArrayList<>();
        for (Object[] r : endedTop(c, any, zone, nasNames, connected, "user_name, NULL::int")) {
            if (r[0] != null) {
                who.add(new EndedTop((String) r[0], (Long) r[2], Map.of("user", (String) r[0])));
            }
        }
        return new EndedSummary(List.copyOf(how), List.copyOf(where), List.copyOf(who));
    }

    /** The three largest groups of two expressions among the filter's sessions that ended badly, with counts. */
    private static List<Object[]> endedTop(Connection c, EndedFilter f, ZoneId zone, Map<Integer, String> nasNames,
            boolean connected, String columns) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = endedWhere(f, zone, nasNames, args, connected);
        try (PreparedStatement st = c.prepareStatement("SELECT " + columns + ", count(*) FROM accounting_session"
                + where + " AND " + TerminateCauses.BADLY + " GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 3")) {
            st.setQueryTimeout(10);
            SqlArgs.bind(st, args);
            List<Object[]> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Object[] {r.getObject(1), r.getObject(2), r.getLong(3)});
                }
            }
            return out;
        }
    }

    static List<Ended> ended(Connection c, String where, List<Object> args, Map<Integer, String> nasNames, int limit,
            long offset) throws SQLException {
        return ended(c, where, args, nasNames, limit, offset, false);
    }

    static List<Ended> ended(Connection c, String where, List<Object> args, Map<Integer, String> nasNames, int limit,
            long offset, boolean connected) throws SQLException {
        return ended(c, where, args, nasNames, limit, offset, connected, " ORDER BY stopped_at DESC, session_key");
    }

    static List<Ended> ended(Connection c, String where, List<Object> args, Map<Integer, String> nasNames, int limit,
            long offset, boolean connected, String orderBy) throws SQLException {
        String sql = "SELECT session_key, user_name, calling_station_id, host(framed_ip), nas_id, nas_device,"
                + " virtual_server, started_at, stopped_at, session_seconds, input_octets, output_octets, close_cause,"
                + " terminate_cause, " + (connected ? Sessions.SSID_SQL + ", nas_port_id" : "NULL, NULL")
                + " FROM accounting_session" + where + orderBy + " LIMIT ? OFFSET ?";
        List<Ended> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(10);
            int i = SqlArgs.bind(st, args);
            st.setInt(i++, limit);
            st.setLong(i, offset);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int nas = r.getInt(5);
                    Timestamp started = r.getTimestamp(8);
                    out.add(new Ended(r.getString(1), r.getString(2), r.getString(3), r.getString(4),
                            nasNames.getOrDefault(nas, "#" + nas), r.getString(6), r.getString(7),
                            started == null ? null : started.toInstant(), r.getTimestamp(9).toInstant(),
                            (Long) r.getObject(10, Long.class), r.getLong(11), r.getLong(12), r.getInt(13),
                            (Integer) r.getObject(14, Integer.class), r.getString(15), r.getString(16), false));
                }
            }
        }
        return out;
    }

    static String endedCsv(List<Ended> rows) {
        StringBuilder out = new StringBuilder("user,mac,ip,nas,device,virtual_server,started,stopped,session_seconds,"
                + "bytes_up,bytes_down,how\r\n");
        for (Ended e : rows) {
            out.append(TacacsCommands.cell(e.user())).append(',').append(TacacsCommands.cell(e.mac())).append(',')
                    .append(TacacsCommands.cell(e.ip())).append(',').append(TacacsCommands.cell(e.nas())).append(',')
                    .append(TacacsCommands.cell(e.device())).append(',')
                    .append(TacacsCommands.cell(e.virtualServer())).append(',')
                    .append(e.started() == null ? "" : e.started().toString()).append(',').append(e.stopped())
                    .append(',').append(e.seconds() == null ? "" : e.seconds()).append(',').append(e.up()).append(',')
                    .append(e.down()).append(',')
                    .append(e.howText()).append(e.howDetail() == null ? "" : " (" + e.howDetail() + ")")
                    .append("\r\n");
        }
        return out.toString();
    }
}
