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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Active sessions (the mockup sessions.html): the sessions the sink holds open ({@code accounting_session} without
 * {@code stopped_at}), searched, filtered and paged; one with the user's last login from the authentication log.
 * Read-only: ending one goes through the servers' CoA API ({@link Realms#disconnectSession}).
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class Sessions {

    static final int PAGE = 50;
    static final int EXPORT_MAX = 10_000;

    @Inject
    AccountingDatabase db;

    /** What to show: a search over user, MAC, IP and session ID; one virtual server and NAS entry; when started. */
    /** A session with no update for longer than this has gone quiet: the ones that turn into a Stop lost. */
    static final Duration QUIET = Duration.ofMinutes(10);

    /**
     * {@code quiet}: only those without an update for {@link #QUIET}; {@code big}: only those over a gigabyte.
     */
    public record Filter(String q, String vs, String nas, String started, int page, String sort, String ssid,
            String via, boolean quiet, boolean big) {

        public Filter(String q, String vs, String nas, String started, int page, String sort, String ssid, String via) {
            this(q, vs, nas, started, page, sort, ssid, via, false, false);
        }

        public Filter {
            ssid = ssid == null ? "" : ssid.trim();
            via = "wifi".equals(via) || "wired".equals(via) || "virtual".equals(via) ? via : "";
            q = q == null ? "" : q.trim();
            vs = vs == null ? "" : vs.trim();
            nas = nas == null ? "" : nas.trim();
            started = "hour".equals(started) || "today".equals(started) ? started : "";
            page = Math.max(0, page);
            sort = "longest".equals(sort) || "traffic".equals(sort) ? sort : "";
        }

        /** Newest first. */
        public Filter(String q, String vs, String nas, String started, int page) {
            this(q, vs, nas, started, page, "");
        }

        /** Every SSID and kind. */
        public Filter(String q, String vs, String nas, String started, int page, String sort) {
            this(q, vs, nas, started, page, sort, "", "");
        }

        /** The order: the newest first, the longest running first, or the most traffic first. */
        String orderBy() {
            return switch (sort) {
                case "longest" -> " ORDER BY started_at ASC NULLS LAST, session_key";
                case "traffic" -> " ORDER BY input_octets + output_octets DESC, session_key";
                default -> " ORDER BY started_at DESC NULLS LAST, session_key";
            };
        }

        boolean looksLikeRange() {
            return Sessions.looksLikeRange(q);
        }

        boolean range() {
            return Sessions.isRange(q);
        }

        public String rangeProblem() {
            return Sessions.rangeProblem(q);
        }
    }

    /** One open session. Octets: input from the user (up), output to the user (down), as the NAS counts them. */
    public record Session(String key, String nas, String device, String sessionId, String multiSessionId,
            String user, String mac, String ip, String nasIp, Instant started, Instant lastUpdate, long up, long down,
            String virtualServer, String calledStation, String nasPortId, Integer nasPortType, String ipv6Prefix) {

        /** A session from a sink before it kept where the device connected (schema version 10). */
        public Session(String key, String nas, String device, String sessionId, String multiSessionId, String user,
                String mac, String ip, String nasIp, Instant started, Instant lastUpdate, long up, long down,
                String virtualServer) {
            this(key, nas, device, sessionId, multiSessionId, user, mac, ip, nasIp, started, lastUpdate, up, down,
                    virtualServer, null, null, null, null);
        }

        /** The access point's MAC in Called-Station-Id; {@code null} without one. */
        public String accessPoint() {
            return Sessions.accessPoint(calledStation);
        }

        /** The SSID after the access point's MAC; {@code null} without one. */
        public String ssid() {
            return Sessions.ssid(calledStation);
        }

        /** What Called-Station-Id names: a switch for a wired session, else an access point (with its SSID). */
        public String stationWord() {
            return nasPortType != null && nasPortType == 15 ? "switch"
                    : nasPortType != null && nasPortType != 19 && ssid() == null ? "device" : "access point";
        }

        /** How the device connected, from NAS-Port-Type: Wi‑Fi, Wired or VPN and PPP; {@code null} when not said. */
        public String kindText() {
            return nasPortType == null ? null : switch (nasPortType) {
                case 19 -> "Wi‑Fi";
                case 15 -> "Wired";
                case 5 -> "VPN or PPP";
                default -> null;
            };
        }

        public String durationText() {
            return started == null ? "—" : Sessions.duration(Duration.between(started, Instant.now()));
        }

        public String trafficText() {
            return Sessions.bytes(up + down);
        }

        public String downText() {
            return Sessions.bytes(down);
        }

        public String upText() {
            return Sessions.bytes(up);
        }

        /** When it started: the time today, else its day too, to the second (the one date rule). */
        public String startedText() {
            return started == null ? "—" : Times.clockOrDay(started);
        }

        /** Its start in short, for the list: {@code 18:26}, or {@code 22 Dec} for an older day. */
        public String startedShort() {
            if (started == null) {
                return "—";
            }
            java.time.ZonedDateTime z = started.atZone(Times.zone());
            return z.toLocalDate().equals(java.time.LocalDate.now(Times.zone()))
                    ? String.format(Locale.ROOT, "%02d:%02d", z.getHour(), z.getMinute())
                    : z.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH));
        }

        public String lastUpdateText() {
            return lastUpdate == null ? "—" : Times.clockOrDay(lastUpdate);
        }

        /** How long since its last update when longer than {@link Sessions#QUIET}, {@code 25 m}; else {@code null}. */
        public String quietText() {
            if (lastUpdate == null) {
                return null;
            }
            Duration d = Duration.between(lastUpdate, Instant.now());
            return d.compareTo(QUIET) < 0 ? null : Sessions.duration(d);
        }
    }

    /** The user's latest accept before now, from the authentication log: its method and what the device got. */
    public record LastLogin(Instant at, String method, String store, String replySummary, String nasPortId,
            String calledStation) {

        public LastLogin(Instant at, String method, String store, String replySummary) {
            this(at, method, store, replySummary, null, null);
        }

        public String accessPoint() {
            return Sessions.accessPoint(calledStation);
        }

        public String ssid() {
            return Sessions.ssid(calledStation);
        }

        public String atText() {
            return Times.dayTime(at);
        }
    }

    /** A page of sessions, how many match in all; {@code off} without a database, {@code problem} when unreadable. */
    /**
     * @param ssids the SSIDs of the open sessions, for the filter; empty when the sink does not keep where devices
     *     connected
     */
    public record Page(List<Session> sessions, long total, int first, boolean more, boolean off, String problem,
            List<String> ssids, boolean connected) {

        public Page(List<Session> sessions, long total, int first, boolean more, boolean off, String problem) {
            this(sessions, total, first, more, off, problem, List.of(), false);
        }

        public int last() {
            return first + sessions.size() - 1;
        }
    }

    /** Open sessions without an update for {@link #QUIET} (of one virtual server when given); -1 unknown. */
    public long quiet(String vs) {
        if (!db.available()) {
            return -1;
        }
        try (Connection c = db.connection();
                PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_session WHERE stopped_at IS"
                        + " NULL AND last_received_at < ?" + (vs == null || vs.isEmpty() ? "" : " AND virtual_server = ?"))) {
            st.setQueryTimeout(10);
            st.setTimestamp(1, Timestamp.from(Instant.now().minus(QUIET)));
            if (vs != null && !vs.isEmpty()) {
                st.setString(2, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                return r.next() ? r.getLong(1) : -1;
            }
        } catch (SQLException e) {
            db.failed("Sessions.quiet", e);
            return -1;
        }
    }

    public Page read(Filter f, ZoneId zone, Map<Integer, String> nasNames) {
        return read(f, zone, nasNames, PAGE);
    }

    Page read(Filter f, ZoneId zone, Map<Integer, String> nasNames, int limit) {
        if (!db.available()) {
            return new Page(List.of(), 0, 0, false, true, null);
        }
        if (f.rangeProblem() != null) { // not sent to the database, which would only say "invalid input syntax"
            return new Page(List.of(), 0, 0, false, false, f.rangeProblem());
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "accounting_session")) {
                return new Page(List.of(), 0, 0, false, false, "No sessions yet: the PostgreSQL sink creates"
                        + " accounting_session when the cluster first exports accounting.");
            }
            boolean connected = connected(c);
            List<Object> args = new ArrayList<>();
            String where = where(f, zone, nasNames, args, connected);
            long total;
            try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_session" + where)) {
                st.setQueryTimeout(10);
                bind(st, args);
                try (ResultSet r = st.executeQuery()) {
                    r.next();
                    total = r.getLong(1);
                }
            }
            List<Session> out = sessions(c, where, args, nasNames, limit, (long) f.page() * limit, f.orderBy());
            return new Page(out, total, f.page() * limit + 1, (long) (f.page() + 1) * limit < total, false, null,
                    connected ? ssids(c, f.vs()) : List.of(), connected);
        } catch (SQLException e) {
            db.failed("Sessions.read", e);
            return new Page(List.of(), 0, 0, false, false, problem(e));
        }
    }

    /** The keys of the open sessions a filter matches (at most {@code max} + 1, to tell "too many"), their NAS ids. */
    public record Matching(List<String> keys, java.util.Set<Integer> nasIds, boolean off, String problem) {}

    public Matching matching(Filter f, ZoneId zone, Map<Integer, String> nasNames, int max) {
        if (!db.available()) {
            return new Matching(List.of(), java.util.Set.of(), true, null);
        }
        try (Connection c = db.connection()) {
            return matching(c, f, zone, nasNames, max);
        } catch (SQLException e) {
            db.failed("Sessions.matching", e);
            return new Matching(List.of(), java.util.Set.of(), false, problem(e));
        }
    }

    static Matching matching(Connection c, Filter f, ZoneId zone, Map<Integer, String> nasNames, int max)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(f, zone, nasNames, args, connected(c));
        try (PreparedStatement st = c.prepareStatement("SELECT session_key, nas_id FROM accounting_session" + where
                + " ORDER BY started_at DESC NULLS LAST, session_key LIMIT ?")) {
            st.setQueryTimeout(20);
            int i = bind(st, args);
            st.setInt(i, max + 1);
            List<String> keys = new ArrayList<>();
            java.util.Set<Integer> nas = new java.util.TreeSet<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    keys.add(r.getString(1));
                    nas.add(r.getInt(2));
                }
            }
            return new Matching(keys, nas, false, null);
        }
    }

    /** Those of {@code keys} that are open, newest first; none when they cannot be read. */
    public List<Session> open(List<String> keys, Map<Integer, String> nasNames) {
        List<Object> ids = new ArrayList<>();
        for (String key : keys) {
            try {
                ids.add(UUID.fromString(key));
            } catch (IllegalArgumentException e) {
                continue; // not a session's key
            }
        }
        if (ids.isEmpty() || !db.available()) {
            return List.of();
        }
        try (Connection c = db.connection()) {
            return sessions(c, " WHERE stopped_at IS NULL AND session_key IN ("
                    + String.join(", ", java.util.Collections.nCopies(ids.size(), "?")) + ")", ids, nasNames, ids.size(), 0);
        } catch (SQLException e) {
            db.failed("Sessions.open", e);
            return List.of();
        }
    }

    /** The open session {@code key}; {@code null} when it ended or is not there. */
    public Session one(String key, Map<Integer, String> nasNames) {
        UUID id;
        try {
            id = UUID.fromString(key);
        } catch (RuntimeException e) {
            return null;
        }
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            List<Session> s = sessions(c, " WHERE stopped_at IS NULL AND session_key = ?", List.of(id), nasNames, 1, 0);
            return s.isEmpty() ? null : s.getFirst();
        } catch (SQLException e) {
            db.failed("Sessions.one", e);
            return null;
        }
    }

    /** {@code s}'s user's latest accept on its virtual server, its device's when it has one; {@code null}: none. */
    public LastLogin lastLogin(Session s) {
        if (!db.available() || s.user() == null) {
            return null;
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return null;
            }
            return lastLogin(c, LoginColumns.of(c), s);
        } catch (SQLException e) {
            db.failed("Sessions.lastLogin", e);
            return null;
        }
    }

    static LastLogin lastLogin(Connection c, LoginColumns cols, Session s) throws SQLException {
        String sql = "SELECT authdate, " + (cols.method() ? "method" : "NULL::text") + ", "
                + (cols.decided() ? "store, reply_summary" : "NULL::text, NULL::text") + ", "
                + (cols.where() ? "nas_port_id, called_station_id" : "NULL::text, NULL::text")
                + " FROM auth_log WHERE " + cols.logins() + " AND username = ? AND reply = 'Access-Accept'"
                + " AND virtual_server = ?" + (s.mac() == null ? "" : " AND calling_station_id = ?")
                + " AND authdate <= now() ORDER BY authdate DESC LIMIT 1";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            st.setString(1, s.user());
            st.setString(2, s.virtualServer());
            if (s.mac() != null) {
                st.setString(3, s.mac());
            }
            try (ResultSet r = st.executeQuery()) {
                return r.next()
                        ? new LastLogin(r.getTimestamp(1).toInstant(), r.getString(2), r.getString(3), r.getString(4),
                                r.getString(5), r.getString(6))
                        : null;
            }
        }
    }

    static String where(Filter f, ZoneId zone, Map<Integer, String> nasNames, List<Object> args) {
        return where(f, zone, nasNames, args, false);
    }

    /** The SSID of a Called-Station-Id ({@code A4-83-E7-00-11-22:staff}) in SQL; NULL when it names none. */
    static final String SSID_SQL = "substring(called_station_id from"
            + " '^(?:(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}):(.+)$')";

    /**
     * @param connected whether the sink keeps where devices connected (schema version 10): without, an SSID or kind
     *     filter matches nothing rather than everything
     */
    static String where(Filter f, ZoneId zone, Map<Integer, String> nasNames, List<Object> args, boolean connected) {
        StringBuilder w = new StringBuilder(" WHERE stopped_at IS NULL");
        if (!f.ssid().isEmpty()) {
            w.append(connected ? " AND " + SSID_SQL + " = ?" : " AND false");
            if (connected) {
                args.add(f.ssid());
            }
        }
        if (!f.via().isEmpty()) {
            w.append(connected ? " AND nas_port_type = " + switch (f.via()) {
                case "wifi" -> 19;
                case "wired" -> 15;
                default -> 5;
            } : " AND false");
        }
        if (!f.vs().isEmpty()) {
            w.append(" AND virtual_server = ?");
            args.add(f.vs());
        }
        if (!f.nas().isEmpty()) {
            List<Integer> ids = nasIds(f.nas(), nasNames);
            w.append(" AND nas_id IN (").append(String.join(", ", java.util.Collections.nCopies(ids.size(), "?")))
                    .append(")");
            args.addAll(ids);
        }
        if (f.quiet()) {
            w.append(" AND last_received_at < ?");
            args.add(Timestamp.from(Instant.now().minus(QUIET)));
        }
        if (f.big()) {
            w.append(" AND input_octets + output_octets >= 1000000000");
        }
        if (!f.started().isEmpty()) {
            Instant now = Instant.now();
            w.append(" AND started_at >= ?");
            args.add(Timestamp.from(f.started().equals("hour") ? now.minusSeconds(3600)
                    : now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()));
        }
        if (f.range()) { // an address range: the sessions whose address, or IPv6 prefix, is in it
            w.append(connected ? " AND (framed_ip <<= ?::inet OR framed_ipv6_prefix <<= ?::inet"
                    + " OR delegated_ipv6_prefix <<= ?::inet)" : " AND framed_ip <<= ?::inet");
            args.add(f.q());
            if (connected) {
                args.add(f.q());
                args.add(f.q());
            }
        } else if (!f.q().isEmpty()) {
            String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String mac = f.q().toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
            boolean macLike = mac.length() >= 4 && mac.length() <= 12 && f.q().matches("[0-9A-Fa-f:.\\- ]+");
            w.append(" AND (user_name ILIKE ? OR acct_session_id ILIKE ? OR host(framed_ip) LIKE ?");
            args.add(like);
            args.add(like);
            args.add(like);
            if (connected) { // where it connected: a port name, an SSID
                w.append(" OR nas_port_id ILIKE ? OR called_station_id ILIKE ?");
                args.add(like);
                args.add(like);
            }
            if (macLike) {
                w.append(" OR lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) LIKE ?");
                args.add("%" + mac + "%");
            } else {
                w.append(" OR calling_station_id ILIKE ?");
                args.add(like);
            }
            w.append(")");
        }
        return w.toString();
    }

    static List<Session> sessions(Connection c, String where, List<Object> args, Map<Integer, String> nasNames,
            int limit, long offset) throws SQLException {
        return sessions(c, where, args, nasNames, limit, offset, new Filter("", "", "", "", 0).orderBy());
    }

    static List<Session> sessions(Connection c, String where, List<Object> args, Map<Integer, String> nasNames,
            int limit, long offset, String orderBy) throws SQLException {
        boolean connected = connected(c);
        String sql = "SELECT session_key, nas_id, nas_device, acct_session_id, acct_multi_session_id, user_name,"
                + " calling_station_id, host(framed_ip), host(nas_ip), started_at, last_received_at, input_octets,"
                + " output_octets, virtual_server, " + (connected ? "called_station_id, nas_port_id, nas_port_type,"
                        + " coalesce(delegated_ipv6_prefix, framed_ipv6_prefix)::text"
                        : "NULL::text, NULL::text, NULL::integer, NULL::text")
                + " FROM accounting_session" + where + orderBy + " LIMIT ? OFFSET ?";
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(10);
            int i = bind(st, args);
            st.setInt(i++, limit);
            st.setLong(i, offset);
            List<Session> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int nas = r.getInt(2);
                    Timestamp started = r.getTimestamp(10);
                    out.add(new Session(r.getString(1), nasNames.getOrDefault(nas, "#" + nas), r.getString(3),
                            r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8),
                            r.getString(9), started == null ? null : started.toInstant(),
                            r.getTimestamp(11).toInstant(), r.getLong(12), r.getLong(13), r.getString(14),
                            r.getString(15), r.getString(16), (Integer) r.getObject(17, Integer.class),
                            r.getString(18)));
                }
            }
            return out;
        }
    }

    private static int bind(PreparedStatement st, List<Object> args) throws SQLException {
        int i = 1;
        for (Object a : args) {
            st.setObject(i++, a);
        }
        return i;
    }

    /** "3 h 24 m", "12 m", "40 s", "2 d 5 h". */
    static String duration(Duration d) {
        long s = Math.max(0, d.getSeconds());
        if (s < 60) {
            return s + " s";
        }
        if (s < 3600) {
            return s / 60 + " m";
        }
        if (s < 86_400) {
            return s / 3600 + " h " + String.format(Locale.ROOT, "%02d", s % 3600 / 60) + " m";
        }
        return s / 86_400 + " d " + s % 86_400 / 3600 + " h";
    }

    /** Bytes in B, KB, MB, GB, TB (powers of 1000, as NAS and operators count traffic). */
    static String bytes(long n) {
        if (n < 1000) {
            return n + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB", "PB"};
        double v = n;
        int u = -1;
        while (v >= 1000 && u < units.length - 1) {
            v /= 1000;
            u++;
        }
        if (v >= 999.5 && u < units.length - 1) { // 999.6 MB reads as 1.0 GB, never as "1000 MB"
            v /= 1000;
            u++;
        }
        return (v < 10 ? String.format(Locale.ROOT, "%.1f", v) : String.format(Locale.ROOT, "%.0f", v)) + " "
                + units[u];
    }

    /** {@code sessions} as CSV (RFC 4180), a header first; times in UTC. */
    static String csv(List<Session> sessions) {
        StringBuilder out = new StringBuilder("user,mac,ip,nas,device,virtual_server,session_id,started,last_update,"
                + "bytes_up,bytes_down\r\n");
        for (Session s : sessions) {
            out.append(TacacsCommands.cell(s.user())).append(',')
                    .append(TacacsCommands.cell(s.mac())).append(',')
                    .append(TacacsCommands.cell(s.ip())).append(',')
                    .append(TacacsCommands.cell(s.nas())).append(',')
                    .append(TacacsCommands.cell(s.device())).append(',')
                    .append(TacacsCommands.cell(s.virtualServer())).append(',')
                    .append(TacacsCommands.cell(s.sessionId())).append(',')
                    .append(s.started() == null ? "" : s.started().toString()).append(',')
                    .append(s.lastUpdate()).append(',')
                    .append(s.up()).append(',')
                    .append(s.down()).append("\r\n");
        }
        return out.toString();
    }

    static String problem(SQLException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if ("42P01".equals(e.getSQLState())) {
            return "No sessions yet: the PostgreSQL sink creates accounting_session when the cluster first exports"
                    + " accounting.";
        }
        if ("22P02".equals(e.getSQLState())) { // a value the search turned into SQL that PostgreSQL does not take
            return "That search is not something sessions can be matched on: check the address or range.";
        }
        if ("42703".equals(e.getSQLState())) {
            return "The sessions table is from an older sink: it needs the columns a newer one adds (nas_device,"
                    + " acct_multi_session_id, virtual_server).";
        }
        return "The accounting database did not answer: " + m.lines().findFirst().orElse(m);
    }

    /** A search that looks like an address range ({@code 10.20.64.0/20}, {@code 2001:db8::/48}). */
    static boolean looksLikeRange(String q) {
        return q.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}/[0-9]{1,3}") || q.matches("[0-9A-Fa-f]*+:[0-9A-Fa-f:]*+/[0-9]{1,3}");
    }

    /** An address range PostgreSQL takes: an IPv4 address and 0–32, or an IPv6 address and 0–128. */
    static boolean isRange(String q) {
        if (!looksLikeRange(q)) {
            return false;
        }
        int slash = q.indexOf('/');
        try {
            java.net.InetAddress a = java.net.InetAddress.ofLiteral(q.substring(0, slash));
            int bits = Integer.parseInt(q.substring(slash + 1));
            return bits >= 0 && bits <= (a instanceof java.net.Inet4Address ? 32 : 128);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Why a search is not the range it looks like; {@code null} when it is one, or looks like none. */
    static String rangeProblem(String q) {
        return looksLikeRange(q) && !isRange(q) ? q + " is not an address range: an IPv4 address with /0 to /32, or an"
                + " IPv6 address with /0 to /128, such as 10.20.64.0/20." : null;
    }

    /**
     * The NAS entries {@code typed} names: the one of that name; else those whose names start with it, ignoring case
     * (a name typed in part); else the id the name would have, which matches nothing known.
     */
    static List<Integer> nasIds(String typed, Map<Integer, String> nasNames) {
        List<Integer> exact = nasNames.entrySet().stream().filter(e -> e.getValue().equals(typed))
                .map(Map.Entry::getKey).toList();
        if (!exact.isEmpty()) {
            return exact;
        }
        String lower = typed.toLowerCase(Locale.ROOT);
        List<Integer> starting = nasNames.entrySet().stream()
                .filter(e -> e.getValue().toLowerCase(Locale.ROOT).startsWith(lower)).map(Map.Entry::getKey)
                .sorted().toList();
        return starting.isEmpty() ? List.of(TacacsLog.fnv1a(typed)) : starting;
    }

    /** How a typed NAS name reads as a filter: "NAS client x", "NAS clients starting with “x”", or none known. */
    static String nasWords(String typed, java.util.Collection<String> names) {
        if (names.contains(typed)) {
            return "NAS client " + typed;
        }
        String lower = typed.toLowerCase(Locale.ROOT);
        return names.stream().anyMatch(n -> n.toLowerCase(Locale.ROOT).startsWith(lower))
                ? "NAS clients starting with \u201c" + typed + "\u201d"
                : "no NAS client named \u201c" + typed + "\u201d";
    }

    /** One line of the summary: what, how many, and the filter that lists them ({@code vs=harbour}). */
    public record Count(String label, long n, String query) {}

    /**
     * Where the open sessions are: per virtual server, the ten NAS clients and SSIDs with the most, and per kind;
     * {@code at} when it was counted. Counting SSIDs reads every open session (0.7 s at 500,000), so it is counted at
     * most once a {@link #SUMMARY_FOR} and shared by every viewer.
     */
    public record Summary(List<Count> virtualServers, List<Count> nasClients, List<Count> ssids, List<Count> kinds,
            Instant at) {

        public String atText() {
            return Times.clock(at);
        }

        public boolean empty() {
            return virtualServers.isEmpty();
        }
    }

    static final Duration SUMMARY_FOR = Duration.ofMinutes(1);

    private volatile Summary summary;

    /** The summary, counted again when older than {@link #SUMMARY_FOR}; {@code null} without a database. */
    public Summary summary(Map<Integer, String> nasNames) {
        Summary s = summary;
        if (s != null && s.at().plus(SUMMARY_FOR).isAfter(Instant.now())) {
            return s;
        }
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "accounting_session")) {
                return null;
            }
            s = summary(c, nasNames, connected(c));
            summary = s;
            return s;
        } catch (SQLException e) {
            db.failed("Sessions.summary", e);
            return s; // the last one, if any: a summary is no reason for an error on the page
        }
    }

    static Summary summary(Connection c, Map<Integer, String> nasNames, boolean connected) throws SQLException {
        List<Count> vss = new ArrayList<>();
        for (Object[] row : rows(c, "SELECT virtual_server, count(*) FROM accounting_session WHERE stopped_at IS NULL"
                + " GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 20")) {
            String vs = row[0] == null ? "default" : (String) row[0];
            vss.add(new Count(vs, (Long) row[1], "vs=" + java.net.URLEncoder.encode(vs, StandardCharsets.UTF_8)));
        }
        List<Count> nas = new ArrayList<>();
        for (Object[] row : rows(c, "SELECT nas_id, count(*) FROM accounting_session WHERE stopped_at IS NULL"
                + " GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 10")) {
            int id = ((Number) row[0]).intValue();
            String name = nasNames.getOrDefault(id, "#" + id);
            nas.add(new Count(name, (Long) row[1], "nas=" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8)));
        }
        List<Count> ssids = new ArrayList<>();
        List<Count> kinds = new ArrayList<>();
        if (connected) {
            for (Object[] row : rows(c, "SELECT " + SSID_SQL + ", count(*) FROM accounting_session WHERE stopped_at IS"
                    + " NULL AND " + SSID_SQL + " IS NOT NULL GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 10")) {
                ssids.add(new Count((String) row[0], (Long) row[1],
                        "ssid=" + java.net.URLEncoder.encode((String) row[0], StandardCharsets.UTF_8)));
            }
            long other = 0;
            for (Object[] row : rows(c, "SELECT coalesce(nas_port_type, -1), count(*) FROM accounting_session WHERE"
                    + " stopped_at IS NULL GROUP BY 1 ORDER BY 2 DESC")) {
                int type = ((Number) row[0]).intValue();
                if (type == 19 || type == 15 || type == 5) {
                    kinds.add(new Count(type == 19 ? "Wi‑Fi" : type == 15 ? "Wired" : "VPN and PPP", (Long) row[1],
                            "via=" + (type == 19 ? "wifi" : type == 15 ? "wired" : "virtual")));
                } else {
                    other += (Long) row[1];
                }
            }
            if (other > 0) { // so the column adds up: no NAS-Port-Type, or another one
                kinds.add(new Count("other or not reported", other, null));
            }
        }
        return new Summary(List.copyOf(vss), List.copyOf(nas), List.copyOf(ssids), List.copyOf(kinds), Instant.now());
    }

    private static List<Object[]> rows(Connection c, String sql) throws SQLException {
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(10);
            List<Object[]> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Object[] {r.getObject(1), r.getLong(2)});
                }
            }
            return out;
        }
    }

    /** How many sessions are open, unfiltered; -1 when not known. */
    public long online() {
        if (!db.available()) {
            return -1;
        }
        try (Connection c = db.connection();
                PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_session"
                        + " WHERE stopped_at IS NULL")) {
            st.setQueryTimeout(5);
            try (ResultSet r = st.executeQuery()) {
                return r.next() ? r.getLong(1) : -1;
            }
        } catch (SQLException e) {
            db.failed("Sessions.online", e);
            return -1;
        }
    }

    /** Whether the sink keeps where devices connected: {@code accounting_session.called_station_id} (schema 10). */
    static boolean connected(Connection c) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT 1 FROM pg_attribute WHERE attrelid ="
                + " to_regclass('accounting_session') AND attname = 'called_station_id' AND NOT attisdropped")) {
            try (ResultSet r = st.executeQuery()) {
                return r.next();
            }
        }
    }

    /**
     * The SSIDs of the open sessions, in name order, at most 50. Over every virtual server by hopping from one SSID to
     * the next through the sink's index on {@link #SSID_SQL} (schema 10): about one lookup per SSID, under a
     * millisecond at 500,000 sessions, where grouping them took 0.7 s. For one virtual server, grouped.
     */
    static List<String> ssids(Connection c, String vs) throws SQLException {
        if (vs.isEmpty()) {
            try (PreparedStatement st = c.prepareStatement("WITH RECURSIVE s AS (SELECT min(" + SSID_SQL + ") AS v"
                    + " FROM accounting_session WHERE stopped_at IS NULL UNION ALL SELECT (SELECT min(" + SSID_SQL
                    + ") FROM accounting_session WHERE stopped_at IS NULL AND " + SSID_SQL + " > s.v) FROM s"
                    + " WHERE s.v IS NOT NULL) SELECT v FROM s WHERE v IS NOT NULL LIMIT 50")) {
                st.setQueryTimeout(5);
                List<String> out = new ArrayList<>();
                try (ResultSet r = st.executeQuery()) {
                    while (r.next()) {
                        out.add(r.getString(1));
                    }
                }
                return out;
            }
        }
        try (PreparedStatement st = c.prepareStatement("SELECT ssid FROM (SELECT " + SSID_SQL + " AS ssid"
                + " FROM accounting_session WHERE stopped_at IS NULL AND called_station_id IS NOT NULL"
                + (vs.isEmpty() ? "" : " AND virtual_server = ?") + ") t WHERE ssid IS NOT NULL"
                + " GROUP BY ssid ORDER BY ssid LIMIT 50")) {
            st.setQueryTimeout(5);
            if (!vs.isEmpty()) {
                st.setString(1, vs);
            }
            List<String> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    if (r.getString(1) != null) {
                        out.add(r.getString(1));
                    }
                }
            }
            return out;
        }
    }

    private static final java.util.regex.Pattern AP_AND_SSID =
            java.util.regex.Pattern.compile("^((?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12})(?::(.+))?$");

    /** The access point's MAC in a Called-Station-Id; the whole value when it is not a MAC; {@code null} without. */
    static String accessPoint(String called) {
        if (called == null || called.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = AP_AND_SSID.matcher(called);
        return m.matches() ? mac(m.group(1)) : null;
    }

    /** A MAC as RADIUS devices most often write it (RFC 3580): {@code A4-83-E7-00-33-01}, whatever it came as. */
    static String mac(String any) {
        String hex = any.replaceAll("[^0-9A-Fa-f]", "").toUpperCase(Locale.ROOT);
        if (hex.length() != 12) {
            return any;
        }
        StringBuilder b = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            b.append(i == 0 ? "" : "-").append(hex, i, i + 2);
        }
        return b.toString();
    }

    /** The SSID after the access point's MAC in a Called-Station-Id; {@code null} without one. */
    static String ssid(String called) {
        if (called == null) {
            return null;
        }
        java.util.regex.Matcher m = AP_AND_SSID.matcher(called);
        return m.matches() ? m.group(2) : null;
    }
}
