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
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Accounting's tabs (the mockups accounting.html, accounting-sessions.html, accounting-usage.html), read from the
 * PostgreSQL sink: the committed records ({@code accounting_event}), the ended sessions and each user's usage
 * ({@code accounting_session}). Read-only.
 */
@ApplicationScoped
public class AccountingData {

    static final int PAGE = 100;

    /** Ended sessions a page: as many as Active sessions shows. */
    static final int ENDED_PAGE = 50;

    /** Records a page: each row is two lines high, so fewer than the other tabs' to stay scannable. */
    static final int RECORDS_PAGE = 50;
    static final int EXPORT_MAX = 10_000;

    /** Acct-Status-Type (RFC 2866) as the records carry it. */
    static final int START = 1;
    static final int STOP = 2;
    static final int INTERIM = 3;
    static final int ACCOUNTING_ON = 7;
    static final int ACCOUNTING_OFF = 8;

    @Inject
    AccountingDatabase db;

    // ---- the records ----

    /** Records to show: of one type, NAS entry, virtual server or session, since a time; older than {@code before}. */
    /**
     * {@code part}: match part of a name, a session id or an address, which reads every record of the time range;
     * without it a search is a user's exact name or a device's whole MAC, found through their sessions with the sink's
     * indexes (schema version 11), however many records are kept.
     */
    public record RecordFilter(String q, String type, String nas, String vs, String window, Instant from, Instant to,
            String session, Long before, boolean part) {

        public RecordFilter(String q, String type, String nas, String vs, String window, Instant from, Instant to,
                String session, Long before) {
            this(q, type, nas, vs, window, from, to, session, before, false);
        }

        /** What the search looks for, in words: a whole MAC, an address or range, a user's exact name, or part of one. */
        public String searchKind() {
            if (q.isEmpty()) {
                return "";
            }
            if (Sessions.isRange(q) || isAddress(q)) {
                return "address";
            }
            if (wholeMac(q) != null) {
                return "mac";
            }
            return part ? "part" : "user";
        }

        public RecordFilter {
            q = q == null ? "" : q.trim();
            type = type != null && List.of("start", "interim", "stop", "on-off").contains(type) ? type : "";
            nas = nas == null ? "" : nas.trim();
            vs = vs == null ? "" : vs.trim();
            // today unless asked: the last 15 minutes of a quiet system opened on an empty list
            window = "15m".equals(window) || "7d".equals(window) || "custom".equals(window) ? window : "today";
            session = session == null ? "" : session.trim();
        }

        /** Without a search or a custom time. */
        public RecordFilter(String type, String nas, String vs, String window, String session, Long before) {
            this("", type, nas, vs, window, null, null, session, before);
        }

        /** Without a search, a time other than the last 15 minutes, or older ones: the list follows new records. */
        public boolean live() {
            return (window.equals("15m") || window.equals("today")) && session.isEmpty() && before == null
                    && q.isEmpty();
        }

        Instant until(Instant now) {
            return "custom".equals(window) && to != null && session.isEmpty() ? to : now.plusSeconds(1);
        }

        Instant since(Instant now, ZoneId zone) {
            if (!session.isEmpty()) {
                return now.minus(Duration.ofDays(400)); // one session's records, however old
            }
            return switch (window) {
                case "today" -> now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
                case "7d" -> now.minus(Duration.ofDays(7));
                case "custom" -> from != null ? from : now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
                default -> now.minus(Duration.ofMinutes(15));
            };
        }
    }

    /** A device's whole MAC (12 hex digits, any separators) as the sink's index keeps it; {@code null} when not one. */
    static String wholeMac(String q) {
        if (!q.matches("[0-9A-Fa-f:.\\- ]+")) {
            return null;
        }
        String hex = q.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        return hex.length() == 12 ? hex : null;
    }

    /**
     * One IPv4 address in its four parts or one IPv6 address. Not {@code 10.21.14}, which Java would read as the old
     * three-part form of 10.21.0.14: that is part of an address.
     */
    static boolean isAddress(String q) {
        if (!q.matches("\\d{1,3}(\\.\\d{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*") || wholeMac(q) != null) {
            return false;
        }
        try {
            java.net.InetAddress.ofLiteral(q);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** One committed record. */
    public record Record(long position, Instant at, int statusType, String user, String nas, String device,
            String virtualServer, Long seconds, long up, long down, Integer terminateCause, String sessionKey,
            java.time.LocalDate commitDay, String eventId, String mac, String ip, Instant sentAt) {

        public Record(long position, Instant at, int statusType, String user, String nas, String device,
                String virtualServer, Long seconds, long up, long down, Integer terminateCause, String sessionKey,
                java.time.LocalDate commitDay, String eventId) {
            this(position, at, statusType, user, nas, device, virtualServer, seconds, up, down, terminateCause,
                    sessionKey, commitDay, eventId, null, null, null);
        }

        public Record(long position, Instant at, int statusType, String user, String nas, String device,
                String virtualServer, Long seconds, long up, long down, Integer terminateCause, String sessionKey,
                java.time.LocalDate commitDay, String eventId, String mac, String ip) {
            this(position, at, statusType, user, nas, device, virtualServer, seconds, up, down, terminateCause,
                    sessionKey, commitDay, eventId, mac, ip, null);
        }

        /** When it happened as the NAS says (its Event-Timestamp), else when it was stored. */
        public Instant happenedAt() {
            return sentAt != null ? sentAt : at;
        }

        /** {@code bad} when the end reason says something went wrong, as Ended sessions marks it. */
        public String causeTone() {
            return terminateCause != null && badCause(terminateCause) ? "bad" : "";
        }

        /** How a record is opened: its day and its id, the table's key. */
        public String id() {
            return commitDay + "_" + eventId;
        }

        /** The time; with its day when it is not today's, so a list over several days is not misread. */
        public String atText() {
            return Times.clockOrDay(at);
        }

        public String typeText() {
            return switch (statusType) {
                case START -> "Start";
                case STOP -> "Stop";
                case INTERIM -> "Interim";
                case ACCOUNTING_ON -> "Accounting-On";
                case ACCOUNTING_OFF -> "Accounting-Off";
                default -> "type " + statusType;
            };
        }

        public boolean onOff() {
            return statusType == ACCOUNTING_ON || statusType == ACCOUNTING_OFF;
        }

        public String causeText() {
            return terminateCause == null ? null : AccountingData.cause(terminateCause);
        }

        public String timeText() {
            return seconds == null || statusType == START ? "—" : Sessions.duration(Duration.ofSeconds(seconds));
        }

        public String downText() {
            return Sessions.bytes(down);
        }

        public String upText() {
            return Sessions.bytes(up);
        }

        public String dataText() {
            return statusType == START || onOff() ? "—" : Sessions.bytes(up + down);
        }
    }

    /** The cards above the records: their rate, the newest one's age, today's ended sessions, lost Stops. */
    public record Cards(double perSecond, Instant newest, long endedToday, long byStop, long byRestart, long byIdle,
            String idleTopNas, long idleTopNasCount, long endedYesterday, long idleYesterday) {

        public Cards(double perSecond, Instant newest, long endedToday, long byStop, long byRestart, long byIdle,
                String idleTopNas, long idleTopNasCount) {
            this(perSecond, newest, endedToday, byStop, byRestart, byIdle, idleTopNas, idleTopNasCount, 0, 0);
        }

        /** The comparison: {@code was 9 % yesterday}; empty without sessions ended yesterday. */
        public String idleWasText() {
            return endedYesterday == 0 ? "" : "was " + Math.round(100.0 * idleYesterday / endedYesterday) + " % yesterday";
        }

        /** The Stop lost share of the sessions ended today, in whole percent; 0 without any. */
        public long idleSharePercent() {
            return endedToday == 0 ? 0 : Math.round(100.0 * byIdle / endedToday);
        }


        public String perSecondText() {
            return perSecond < 10 ? String.format(Locale.ROOT, "%.1f", perSecond) : String.format(Locale.ROOT, "%,.0f",
                    perSecond);
        }

        public String newestText() {
            if (newest == null) {
                return null;
            }
            long s = Math.max(0, Duration.between(newest, Instant.now()).getSeconds());
            return s < 60 ? s + " s ago" : s < 3600 ? s / 60 + " min ago" : Times.clockOrDay(newest);
        }

        public String share(long n) {
            return endedToday == 0 ? "0" : String.format(Locale.ROOT, "%.0f", 100.0 * n / endedToday);
        }

        public String idleTopShare() {
            return byIdle == 0 ? "0" : String.format(Locale.ROOT, "%.0f", 100.0 * idleTopNasCount / byIdle);
        }
    }

    public record Records(List<Record> records, boolean more, Cards cards, boolean off, String problem, long total) {

        public Records(List<Record> records, boolean more, Cards cards, boolean off, String problem) {
            this(records, more, cards, off, problem, -1);
        }

        /** "100 records", "10,000+ records"; empty when not counted. */
        public String totalText() {
            return total < 0 ? "" : (total > COUNT_MAX ? io.radiusward.console.Numbers.grouped(COUNT_MAX) + "+"
                    : io.radiusward.console.Numbers.grouped(total)) + (total == 1 ? " record" : " records");
        }
    }

    /** Counted up to this many. */
    static final int COUNT_MAX = 10_000;

    public Records records(RecordFilter f, ZoneId zone, Map<Integer, String> nasNames, int limit, boolean cards) {
        if (!db.available()) {
            return new Records(List.of(), false, null, true, null);
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "accounting_event")) {
                return new Records(List.of(), false, null, false, "No accounting yet: the PostgreSQL sink creates"
                        + " its tables when the cluster first exports accounting.");
            }
            if (Sessions.rangeProblem(f.q()) != null) {
                return new Records(List.of(), false, null, false, Sessions.rangeProblem(f.q()));
            }
            List<Record> rows = records(c, f, zone, nasNames, limit + 1);
            boolean more = rows.size() > limit;
            long total = recordsCount(c, f, zone, nasNames);
            return new Records(more ? List.copyOf(rows.subList(0, limit)) : rows, more,
                    cards ? cards(c, f.vs(), zone, nasNames) : null, false, null, total);
        } catch (SQLException e) {
            db.failed("AccountingData.records", e);
            return new Records(List.of(), false, null, false, Sessions.problem(e));
        }
    }

    /** {@code FROM accounting_event WHERE …} for {@code f}, its values added to {@code args}: the list's and the count's. */
    static String recordsFrom(RecordFilter f, ZoneId zone, Map<Integer, String> nasNames, List<Object> args) {
        Instant now = Instant.now();
        Instant since = f.since(now, zone);
        StringBuilder sql = new StringBuilder(" FROM accounting_event WHERE commit_day >= ? AND received_at >= ?"
                + " AND received_at < ?");
        // the sink's commit_day is the UTC day of received_at (both the commit time): exactly the partitions in range.
        // A day more would cost a whole partition: a list read newest first walks it all to find none in range.
        args.add(java.sql.Date.valueOf(since.atZone(java.time.ZoneOffset.UTC).toLocalDate()));
        args.add(Timestamp.from(since));
        args.add(Timestamp.from(f.until(now)));
        switch (f.searchKind()) {
            case "address" -> { // an address or a range: matched as one
                sql.append(" AND framed_ip <<= ?::inet");
                args.add(f.q());
            }
            case "mac" -> { // the device's sessions, by the sink's index on their MAC
                sql.append(" AND session_key IN (SELECT session_key FROM accounting_session WHERE"
                        + " lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) = ?)");
                args.add(wholeMac(f.q()));
            }
            case "user" -> { // the user's sessions, by the sink's index on their name
                sql.append(" AND session_key IN (SELECT session_key FROM accounting_session WHERE user_name = ?)");
                args.add(f.q());
            }
            case "part" -> { // part of a name, a session id, an address or a MAC: every record of the range is read
                String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                String mac = f.q().toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
                boolean macLike = mac.length() >= 4 && mac.length() <= 12 && f.q().matches("[0-9A-Fa-f:.\\- ]+");
                sql.append(" AND (user_name ILIKE ? OR acct_session_id ILIKE ? OR host(framed_ip) LIKE ?");
                args.add(like);
                args.add(like);
                args.add(like);
                if (macLike) {
                    sql.append(" OR lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) LIKE ?");
                    args.add("%" + mac + "%");
                }
                sql.append(")");
            }
            default -> {
                // no search
            }
        }
        switch (f.type()) {
            case "start" -> sql.append(" AND status_type = " + START);
            case "interim" -> sql.append(" AND status_type = " + INTERIM);
            case "stop" -> sql.append(" AND status_type = " + STOP);
            case "on-off" -> sql.append(" AND status_type IN (" + ACCOUNTING_ON + ", " + ACCOUNTING_OFF + ")");
            default -> {
                // every type
            }
        }
        if (!f.nas().isEmpty()) { // a name typed in part: the NAS clients it starts
            List<Integer> ids = Sessions.nasIds(f.nas(), nasNames);
            sql.append(" AND nas_id IN (").append(String.join(", ", java.util.Collections.nCopies(ids.size(), "?")))
                    .append(")");
            args.addAll(ids);
        }
        if (!f.vs().isEmpty()) {
            sql.append(" AND virtual_server = ?");
            args.add(f.vs());
        }
        if (!f.session().isEmpty()) {
            sql.append(" AND session_key = ?");
            args.add(uuid(f.session()));
        }
        if (f.before() != null) {
            sql.append(" AND log_position < ?");
            args.add(f.before());
        }
        return sql.toString();
    }

    /** How many records {@code f} matches, counted up to {@link #COUNT_MAX} so a wide window stays quick. */
    static long recordsCount(Connection c, RecordFilter f, ZoneId zone, Map<Integer, String> nasNames)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String from = recordsFrom(f, zone, nasNames, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM (SELECT 1" + from + " LIMIT "
                + (COUNT_MAX + 1) + ") t")) {
            st.setQueryTimeout(10);
            bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                return r.getLong(1);
            }
        }
    }

    static List<Record> records(Connection c, RecordFilter f, ZoneId zone, Map<Integer, String> nasNames, int limit)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT log_position, received_at, status_type, user_name, nas_id,"
                + " nas_device, virtual_server, session_seconds, input_octets, output_octets, terminate_cause,"
                + " session_key, commit_day, event_id, calling_station_id, host(framed_ip), source_event_at"
                + recordsFrom(f, zone, nasNames, args));
        sql.append(" ORDER BY log_position DESC LIMIT ?");
        args.add(limit);
        List<Record> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql.toString())) {
            st.setQueryTimeout(10);
            bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int nas = r.getInt(5);
                    out.add(new Record(r.getLong(1), r.getTimestamp(2).toInstant(), r.getInt(3), r.getString(4),
                            nasNames.getOrDefault(nas, "#" + nas), r.getString(6), r.getString(7),
                            (Long) r.getObject(8, Long.class), r.getLong(9), r.getLong(10),
                            (Integer) r.getObject(11, Integer.class), r.getString(12),
                            r.getDate(13).toLocalDate(), r.getString(14), r.getString(15), r.getString(16),
                            r.getTimestamp(17) == null ? null : r.getTimestamp(17).toInstant()));
                }
            }
        }
        return out;
    }

    /** One attribute as the record carries it: its dictionary name, its values in JSON. */
    public record Attribute(String name, String values) {}

    /** A record opened: when the NAS sent it and when it was committed, from where, the session so far, its attributes. */
    public record RecordDetail(Record record, Instant sentAt, String nasIp, Integer serverId, String sessionId,
            List<Attribute> attributes) {

        public String sentText() {
            return sentAt == null ? null : Times.clockOrDay(sentAt);
        }

        /** How long after the NAS sent it the cluster committed it; {@code null} without an Event-Timestamp. */
        public String delayText() {
            if (sentAt == null) {
                return null;
            }
            long ms = Duration.between(sentAt, record.at()).toMillis();
            return ms < 0 ? "before the NAS's clock said it was sent (the clocks differ)"
                    : ms < 1000 ? ms + " ms later" : ms < 60_000 ? String.format(Locale.ROOT, "%.1f s later", ms / 1000.0)
                    : Sessions.duration(Duration.ofMillis(ms)) + " later";
        }

        /** The attributes as lines, for Copy. */
        public String attributesText() {
            StringBuilder out = new StringBuilder();
            attributes.forEach(a -> out.append(a.name()).append(" = ").append(a.values()).append('\n'));
            return out.toString();
        }
    }

    /** The record {@code id} ({@code commit_day_eventId}); {@code null} when it is not there. */
    public RecordDetail record(String id, Map<Integer, String> nasNames) {
        int split = id == null ? -1 : id.indexOf('_');
        if (split < 0 || !db.available()) {
            return null;
        }
        java.time.LocalDate day;
        UUID event;
        try {
            day = java.time.LocalDate.parse(id.substring(0, split));
            event = UUID.fromString(id.substring(split + 1));
        } catch (RuntimeException e) {
            return null;
        }
        try (Connection c = db.connection()) {
            return record(c, day, event, nasNames);
        } catch (SQLException e) {
            db.failed("AccountingData.record", e);
            return null;
        }
    }

    static RecordDetail record(Connection c, java.time.LocalDate day, UUID event, Map<Integer, String> nasNames)
            throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT log_position, received_at, status_type, user_name,"
                + " nas_id, nas_device, virtual_server, session_seconds, input_octets, output_octets, terminate_cause,"
                + " session_key, commit_day, event_id, source_event_at, host(nas_ip), server_id, acct_session_id,"
                + " attributes::text, calling_station_id, host(framed_ip) FROM accounting_event"
                + " WHERE commit_day = ? AND event_id = ?")) {
            st.setQueryTimeout(10);
            st.setDate(1, java.sql.Date.valueOf(day));
            st.setObject(2, event);
            try (ResultSet r = st.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                int nas = r.getInt(5);
                Record rec = new Record(r.getLong(1), r.getTimestamp(2).toInstant(), r.getInt(3), r.getString(4),
                        nasNames.getOrDefault(nas, "#" + nas), r.getString(6), r.getString(7),
                        (Long) r.getObject(8, Long.class), r.getLong(9), r.getLong(10),
                        (Integer) r.getObject(11, Integer.class), r.getString(12), r.getDate(13).toLocalDate(),
                        r.getString(14));
                Timestamp sent = r.getTimestamp(15);
                List<Attribute> all = new ArrayList<>();
                typed(all, "User-Name", quoted(rec.user()));
                typed(all, "Acct-Status-Type", statusName(rec.statusType()));
                typed(all, "Acct-Session-Id", quoted(r.getString(18)));
                typed(all, "NAS-IP-Address", r.getString(16));
                typed(all, "Calling-Station-Id", quoted(r.getString(20)));
                typed(all, "Framed-IP-Address", r.getString(21));
                if (rec.seconds() != null) {
                    typed(all, "Acct-Session-Time", Long.toString(rec.seconds()));
                }
                if (rec.statusType() != START && !rec.onOff()) {
                    typed(all, "Acct-Input-Octets (with Gigawords)", Long.toString(rec.up()));
                    typed(all, "Acct-Output-Octets (with Gigawords)", Long.toString(rec.down()));
                }
                if (rec.terminateCause() != null) {
                    typed(all, "Acct-Terminate-Cause", cause(rec.terminateCause()));
                }
                if (sent != null) {
                    typed(all, "Event-Timestamp", sent.toInstant().toString());
                }
                all.addAll(attributes(r.getString(19)));
                return new RecordDetail(rec, sent == null ? null : sent.toInstant(), r.getString(16),
                        (Integer) r.getObject(17, Integer.class), r.getString(18), List.copyOf(all));
            }
        }
    }

    private static void typed(List<Attribute> out, String name, String value) {
        if (value != null) {
            out.add(new Attribute(name, value));
        }
    }

    private static String quoted(String s) {
        return s == null || s.isEmpty() ? null : "\"" + s + "\"";
    }

    /** Acct-Status-Type (RFC 2866 §5.1) by its dictionary name. */
    static String statusName(int value) {
        return switch (value) {
            case 1 -> "Start";
            case 2 -> "Stop";
            case 3 -> "Interim-Update";
            case 7 -> "Accounting-On";
            case 8 -> "Accounting-Off";
            default -> Integer.toString(value);
        };
    }

    /**
     * An IPv6 prefix attribute's value as the export writes it, {@code {"base64": …}} of its RFC 3162 bytes (a reserved
     * byte, the length, the prefix), as {@code 2001:db8:a:100::/56}; {@code null} when it is not one.
     */
    static String ipv6Prefix(Object value) {
        if (!(value instanceof io.vertx.core.json.JsonObject o) || o.getString("base64") == null) {
            return null;
        }
        try {
            byte[] raw = java.util.Base64.getDecoder().decode(o.getString("base64"));
            int bits = raw.length >= 2 ? raw[1] & 0xFF : -1;
            if (bits < 0 || bits > 128 || raw.length - 2 > 16 || (raw.length - 2) * 8 < bits) {
                return null;
            }
            byte[] address = new byte[16];
            System.arraycopy(raw, 2, address, 0, raw.length - 2);
            return ipv6Text(address) + "/" + bits;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** 16 bytes as RFC 5952 writes them: lowercase, no leading zeros, the longest run of zero groups as {@code ::}. */
    static String ipv6Text(byte[] a) {
        int[] g = new int[8];
        for (int k = 0; k < 8; k++) {
            g[k] = ((a[2 * k] & 0xFF) << 8) | (a[2 * k + 1] & 0xFF);
        }
        int bestStart = -1;
        int bestLength = 1; // a single zero group stays "0"
        for (int k = 0; k < 8; ) {
            if (g[k] != 0) {
                k++;
                continue;
            }
            int start = k;
            while (k < 8 && g[k] == 0) {
                k++;
            }
            if (k - start > bestLength) {
                bestStart = start;
                bestLength = k - start;
            }
        }
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < 8; k++) {
            if (k == bestStart) {
                out.append(k == 0 ? "::" : ":");
                k += bestLength - 1;
                continue;
            }
            out.append(Integer.toHexString(g[k]));
            if (k < 7) {
                out.append(':');
            }
        }
        return out.toString();
    }

    /** The canonical attribute JSON ({@code {"Name":[value, …], …}}) as rows; empty without it. */
    static List<Attribute> attributes(String json) {
        List<Attribute> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            io.vertx.core.json.JsonObject o = new io.vertx.core.json.JsonObject(json);
            for (String name : o.fieldNames()) {
                Object v = o.getValue(name);
                String values;
                if (v instanceof io.vertx.core.json.JsonArray a) {
                    List<String> each = new ArrayList<>();
                    for (Object x : a) {
                        String prefix = name.endsWith("IPv6-Prefix") ? ipv6Prefix(x) : null;
                        each.add(prefix != null ? prefix : x instanceof String s ? "\"" + s + "\"" : String.valueOf(x));
                    }
                    values = String.join(", ", each);
                } else {
                    values = String.valueOf(v);
                }
                out.add(new Attribute(name, values));
            }
        } catch (RuntimeException e) {
            out.add(new Attribute("(not readable)", json));
        }
        return out;
    }

    /** Today's ended sessions and lost Stops, of one virtual server when given; {@code null} when not readable. */
    public Cards cards(String vs, ZoneId zone, Map<Integer, String> nasNames) {
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            return TacacsLog.exists(c, "accounting_session") && TacacsLog.exists(c, "accounting_event")
                    ? cards(c, vs, zone, nasNames) : null;
        } catch (SQLException e) {
            db.failed("AccountingData.cards", e);
            return null;
        }
    }

    static Cards cards(Connection c, String vs, ZoneId zone, Map<Integer, String> nasNames) throws SQLException {
        Instant now = Instant.now();
        Instant midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        String only = vs.isEmpty() ? "" : " AND virtual_server = ?";
        double perSecond;
        Instant newest;
        // the last minute only, and the newest by the highest position: both read the few rows they need
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM accounting_event WHERE commit_day >= ?"
                + " AND received_at >= ?" + only)) {
            st.setQueryTimeout(10);
            st.setDate(1, java.sql.Date.valueOf(now.minusSeconds(60).atZone(java.time.ZoneOffset.UTC).toLocalDate()));
            st.setTimestamp(2, Timestamp.from(now.minusSeconds(60)));
            if (!vs.isEmpty()) {
                st.setString(3, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                r.next();
                perSecond = r.getLong(1) / 60.0;
            }
        }
        try (PreparedStatement st = c.prepareStatement("SELECT received_at FROM accounting_event WHERE commit_day >= ?"
                + only + " ORDER BY log_position DESC LIMIT 1")) {
            st.setQueryTimeout(10);
            st.setDate(1, java.sql.Date.valueOf(LocalDate.now(java.time.ZoneOffset.UTC).minusDays(2)));
            if (!vs.isEmpty()) {
                st.setString(2, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                newest = r.next() ? r.getTimestamp(1).toInstant() : null;
            }
        }
        long ended;
        long restart;
        long idle;
        long endedYesterday;
        long idleYesterday;
        Instant yesterday = midnight.atZone(zone).minusDays(1).toInstant();
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FILTER (WHERE stopped_at >= ?),"
                + " count(*) FILTER (WHERE stopped_at >= ? AND close_cause = " + VirtualServerAccounting.NAS_RESTART
                + "), count(*) FILTER (WHERE stopped_at >= ? AND close_cause = " + VirtualServerAccounting.IDLE_TIMEOUT
                + "), count(*) FILTER (WHERE stopped_at < ?), count(*) FILTER (WHERE stopped_at < ? AND close_cause = "
                + VirtualServerAccounting.IDLE_TIMEOUT + ") FROM accounting_session WHERE stopped_at >= ?" + only)) {
            st.setQueryTimeout(10);
            for (int i = 1; i <= 5; i++) {
                st.setTimestamp(i, Timestamp.from(midnight));
            }
            st.setTimestamp(6, Timestamp.from(yesterday));
            if (!vs.isEmpty()) {
                st.setString(7, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                r.next();
                ended = r.getLong(1);
                restart = r.getLong(2);
                idle = r.getLong(3);
                endedYesterday = r.getLong(4);
                idleYesterday = r.getLong(5);
            }
        }
        String topNas = null;
        long topCount = 0;
        if (idle > 0) {
            try (PreparedStatement st = c.prepareStatement("SELECT nas_id, count(*) FROM accounting_session"
                    + " WHERE stopped_at >= ? AND close_cause = " + VirtualServerAccounting.IDLE_TIMEOUT + only
                    + " GROUP BY nas_id ORDER BY count(*) DESC, nas_id LIMIT 1")) {
                st.setQueryTimeout(10);
                st.setTimestamp(1, Timestamp.from(midnight));
                if (!vs.isEmpty()) {
                    st.setString(2, vs);
                }
                try (ResultSet r = st.executeQuery()) {
                    if (r.next()) {
                        int nas = r.getInt(1);
                        topNas = nasNames.getOrDefault(nas, "#" + nas);
                        topCount = r.getLong(2);
                    }
                }
            }
        }
        return new Cards(perSecond, newest, ended, ended - restart - idle, restart, idle, topNas, topCount,
                endedYesterday, idleYesterday);
    }

    // ---- the ended sessions ----

    /** Ended sessions to show: by how they ended, of one NAS entry or virtual server, since a time; a page. */
    /**
     * How a session ended, as a filter: by how it was closed ({@code stop}, {@code restart}, {@code idle},
     * {@code operator}), and the quick ones: the carrier lost, ended by an admin. More than a gigabyte is a filter of
     * its own ({@code big}), so it combines with any of them.
     */
    static final java.util.Set<String> HOWS =
            java.util.Set.of("stop", "restart", "idle", "operator", "lost-carrier", "admin", "badly");

    /** RFC 2866 end reasons that say something went wrong: Lost-Carrier, Lost-Service, Admin-Reset, Admin-Reboot,
     * Port-Error, NAS-Error, Service-Unavailable. */
    static boolean badCause(int terminateCause) {
        return switch (terminateCause) {
            case 2, 3, 6, 7, 8, 9, 15 -> true;
            default -> false;
        };
    }

    /**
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
            return terminateCause != null && badCause(terminateCause) ? "bad" : "";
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
                    : AccountingData.cause(terminateCause);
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
                bind(st, args);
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
            db.failed("AccountingData.ended", e);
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
            case "badly" -> w.append(" AND " + BADLY); // every ending the summary counts as bad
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
            db.failed("AccountingData.userOnline", e);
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
                bind(st, args);
                try (ResultSet r = st.executeQuery()) {
                    return r.next() ? r.getLong(1) : 0;
                }
            }
        } catch (SQLException e) {
            db.failed("AccountingData.idleCount", e);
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
            db.failed("AccountingData.endedOne", e);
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
            bind(st, args);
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
                    + slice.toMillis() + ")::int, count(*) FILTER (WHERE " + BADLY + "), count(*) FILTER (WHERE NOT "
                    + BADLY + ") FROM accounting_session" + where + " GROUP BY 1")) {
                st.setQueryTimeout(10);
                bind(st, args);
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
            db.failed("AccountingData.endedStrip", e);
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

    /** What "ended badly" means: the Stop lost, the NAS restarted, an operator closed it, or a bad reason. */
    static final String BADLY = "(close_cause IN (" + VirtualServerAccounting.IDLE_TIMEOUT + ", "
            + VirtualServerAccounting.NAS_RESTART + ", " + VirtualServerAccounting.OPERATOR + ")"
            + " OR terminate_cause IN (2, 3, 6, 7, 8, 9, 15))";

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
                + where + " AND " + BADLY + " GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 3")) {
            st.setQueryTimeout(10);
            bind(st, args);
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
            int i = bind(st, args);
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

    // ---- usage per user ----

    /**
     * A month (yyyy-MM, else this one), or {@code custom}: the days {@code fromDay} to {@code toDay}, both included; a
     * virtual server, a user and a group.
     */
    /** The orders of Usage per user: most data, longest online, most sessions, by name. */
    static final java.util.Map<String, String> USAGE_ORDERS = java.util.Map.of( // over the columns both queries name
            "data", "down + up DESC",
            "online", "sec DESC",
            "sessions", "n DESC",
            "down", "down DESC",
            "up", "up DESC",
            "user", "user_name");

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
            bind(st, args);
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
            boolean groups = TacacsLog.exists(c, "auth_log") && LoginLog.columns(c).decided();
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
            db.failed("AccountingData.usage", e);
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

    /** A text or number array bound as one parameter (the cached sums, sent with the query). */
    record SqlArray(String type, Object[] values) {}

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
        args.add(new SqlArray("text", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::user).toArray()));
        args.add(new SqlArray("text", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::virtualServer)
                .toArray()));
        args.add(new SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::sessions)
                .toArray()));
        args.add(new SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::seconds)
                .toArray()));
        args.add(new SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::down).toArray()));
        args.add(new SqlArray("bigint", rows.stream().map(io.radiusward.console.usage.UsageMonths.Row::up).toArray()));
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
            bind(st, args);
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

    // ---- shared ----

    /** Acct-Terminate-Cause (RFC 2866 §5.10) in words. */
    static String cause(int value) {
        return switch (value) {
            case 1 -> "User-Request";
            case 2 -> "Lost-Carrier";
            case 3 -> "Lost-Service";
            case 4 -> "Idle-Timeout";
            case 5 -> "Session-Timeout";
            case 6 -> "Admin-Reset";
            case 7 -> "Admin-Reboot";
            case 8 -> "Port-Error";
            case 9 -> "NAS-Error";
            case 10 -> "NAS-Request";
            case 11 -> "NAS-Reboot";
            case 12 -> "Port-Unneeded";
            case 13 -> "Port-Preempted";
            case 14 -> "Port-Suspended";
            case 15 -> "Service-Unavailable";
            case 16 -> "Callback";
            case 17 -> "User-Error";
            case 18 -> "Host-Request";
            default -> "cause " + value;
        };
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

    static int idOf(String nas, Map<Integer, String> nasNames) {
        return nasNames.entrySet().stream().filter(e -> e.getValue().equals(nas)).map(Map.Entry::getKey).findFirst()
                .orElse(TacacsLog.fnv1a(nas));
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (RuntimeException e) {
            return new UUID(0, 0); // matches nothing
        }
    }

    private static int bind(PreparedStatement st, List<Object> args) throws SQLException {
        int i = 1;
        for (Object a : args) {
            if (a instanceof SqlArray arr) { // the cached sums: one array parameter each
                st.setArray(i++, st.getConnection().createArrayOf(arr.type(), arr.values()));
            } else {
                st.setObject(i++, a);
            }
        }
        return i;
    }

    // ---- CSV ----

    static String recordsCsv(List<Record> rows) {
        StringBuilder out = new StringBuilder("committed,type,user,nas,device,virtual_server,session_seconds,bytes_up,"
                + "bytes_down,terminate_cause\r\n");
        for (Record r : rows) {
            out.append(r.at()).append(',').append(r.typeText()).append(',')
                    .append(TacacsCommands.cell(r.user())).append(',').append(TacacsCommands.cell(r.nas())).append(',')
                    .append(TacacsCommands.cell(r.device())).append(',')
                    .append(TacacsCommands.cell(r.virtualServer())).append(',')
                    .append(r.seconds() == null ? "" : r.seconds()).append(',').append(r.up()).append(',')
                    .append(r.down()).append(',').append(r.causeText() == null ? "" : r.causeText()).append("\r\n");
        }
        return out.toString();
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
