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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Accounting's Records tab, read from the PostgreSQL sink: the committed records ({@code accounting_event}), one of them
 * with its attributes, and the cards above the list. Read-only.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class AccountingRecords {

    /** Records a page: each row is two lines high, so fewer than the other tabs' to stay scannable. */
    static final int RECORDS_PAGE = 50;

    /** Acct-Status-Type (RFC 2866) as the records carry it. */
    static final int START = 1;
    static final int STOP = 2;
    static final int INTERIM = 3;
    static final int ACCOUNTING_ON = 7;
    static final int ACCOUNTING_OFF = 8;

    @Inject
    AccountingDatabase db;

    /**
     * Records to show: of one type, NAS entry, virtual server or session, since a time; older than {@code before}.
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
        if (!q.matches("\\d{1,3}(\\.\\d{1,3}){3}|[0-9A-Fa-f]*+:[0-9A-Fa-f:.]*+") || wholeMac(q) != null) {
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
            return terminateCause != null && TerminateCauses.badCause(terminateCause) ? "bad" : "";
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
            return terminateCause == null ? null : TerminateCauses.cause(terminateCause);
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
            db.failed("records", e);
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
            SqlArgs.bind(st, args);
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
            SqlArgs.bind(st, args);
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
            db.failed("record", e);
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
                    typed(all, "Acct-Terminate-Cause", TerminateCauses.cause(rec.terminateCause()));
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
            db.failed("cards", e);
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

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (RuntimeException e) {
            return new UUID(0, 0); // matches nothing
        }
    }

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
}
