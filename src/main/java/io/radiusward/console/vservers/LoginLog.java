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
import java.util.Map;
import java.util.Locale;

/**
 * The Login log (the mockup logins.html): every RADIUS and TACACS+ login the RADIUS servers decided, from their
 * authentication log in PostgreSQL ({@code auth_log}, ADR 0058), read-only (notes/architecture.md 1.13). TACACS+
 * command authorizations are on the TACACS+ page, not here.
 */
@ApplicationScoped
public class LoginLog {

    /** At most this many rows a page. */
    static final int PAGE = 50;

    @Inject
    AccountingDatabase db;

    /**
     * The kinds a filter offers: by protocol, by how the device connected (the NAS-Port-Type it sent), devices that log
     * in with their MAC as user name, and TACACS+ authorizations of a command.
     */
    static final List<String> KINDS = List.of("radius", "wifi", "wired", "virtual", "mac", "tacacs", "commands");

    /** What to show: a search, filters, a time window, and where the page starts ({@code before}: an id, older rows). */
    /** {@code why}: a kind of reject, for the quick filters: a wrong password, a user no store knows. */
    static final List<String> WHYS = List.of("password", "unknown");

    /** {@code ssid}: the SSID itself, not a word that a user's name may hold too. */
    public record Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
            Instant from, Instant to, Long before, String why, String ssid, String user, boolean group, String device,
            String groupSort, int groupPage, String inGroup, String gave) {

        /** No group's: the Authorization tab's "in no group", and a reply of none. */
        static final String NONE = "-";

        public Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
                Instant from, Instant to, Long before, String why, String ssid, String user, boolean group,
                String device, String groupSort, int groupPage) {
            this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, user, group, device, groupSort,
                    groupPage, "", "");
        }

        public Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
                Instant from, Instant to, Long before, String why, String ssid, String user, boolean group) {
            this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, user, group, "", "", 0);
        }

        public Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
                Instant from, Instant to, Long before, String why, String ssid) {
            this(q, vs, nas, kind, result, reason, window, from, to, before, why, ssid, "", false);
        }

        /** The same filter without the result and reason: what the counts and the strip over time count. */
        Filter anyResult() {
            return new Filter(q, vs, nas, kind, "", "", window, from, to, null, "", ssid, user, false, device, "", 0,
                    inGroup, gave);
        }

        public Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
                Instant from, Instant to, Long before) {
            this(q, vs, nas, kind, result, reason, window, from, to, before, "");
        }

        public Filter(String q, String vs, String nas, String kind, String result, String reason, String window,
                Instant from, Instant to, Long before, String why) {
            this(q, vs, nas, kind, result, reason, window, from, to, before, why, "");
        }

        public Filter {
            inGroup = inGroup == null ? "" : inGroup.trim();
            gave = gave == null ? "" : gave.trim();
            device = device == null ? "" : device.trim();
            groupSort = "last".equals(groupSort) ? groupSort : ""; // most repeats first, unless the newest asked
            groupPage = Math.max(0, Math.min(groupPage, 10_000));
            user = user == null ? "" : user.trim();
            ssid = ssid == null ? "" : ssid.trim();
            why = why != null && WHYS.contains(why) ? why : "";
            q = q == null ? "" : q.trim();
            vs = vs == null ? "" : vs.trim();
            nas = nas == null ? "" : nas.trim();
            kind = kind != null && KINDS.contains(kind) ? kind : "";
            result = "rejected".equals(result) || "accepted".equals(result) || "without-code".equals(result) ? result
                    : "";
            reason = reason == null ? "" : reason.trim();
            window = switch (window == null ? "" : window) {
                case "today", "7d", "custom" -> window;
                default -> "hour";
            };
        }

        /** From when, where the viewer is. */
        Instant since(Instant now, ZoneId zone) {
            return switch (window) {
                case "today" -> now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
                case "7d" -> now.minus(Duration.ofDays(7));
                case "custom" -> from != null ? from : now.minus(Duration.ofHours(1));
                default -> now.minus(Duration.ofHours(1));
            };
        }

        Instant until(Instant now) {
            return "custom".equals(window) && to != null ? to : now;
        }

        /** The window in words, for the tiles and the footer. */
        public String windowText() {
            return switch (window) {
                case "today" -> "today";
                case "7d" -> "in 7 days";
                case "custom" -> from == null && to == null ? "last hour (no dates chosen)" : "in the chosen time";
                default -> "last hour";
            };
        }

        /** The window in a sentence: "in the last 7 days", "in the last hour", "today". */
        public String windowLong() {
            return switch (window) {
                case "today" -> "today";
                case "7d" -> "in the last 7 days";
                case "custom" -> from == null && to == null ? "in the last hour (no dates chosen)" : "in the chosen time";
                default -> "in the last hour";
            };
        }

        /** The window before this one, as long, in words: what the trend compares with. */
        public String previousText() {
            return switch (window) {
                case "7d" -> "the 7 days before";
                case "hour" -> "the hour before";
                default -> "the same time before";
            };
        }

        /** Custom, but no start given: the page asks for one. */
        public boolean customWithoutDates() {
            return "custom".equals(window) && from == null && to == null;
        }
    }

    /** One login: when, who, from which device, on which NAS and virtual server, by which protocol, the result. */
    public record Login(long id, Instant at, String user, String device, String nas, String virtualServer,
            String protocol, boolean accepted, String reason, Integer serverId, String method, String nasPortType,
            String store, String groups, String replySummary, Boolean oneTimeCode, String command, String nasPortId,
            String calledStation) {

        /** The access point's MAC in Called-Station-Id ({@code A4-83-E7-00-11-22:staff}); {@code null} without one. */
        public String accessPoint() {
            if (calledStation == null || calledStation.isBlank()) {
                return null;
            }
            int colon = ssidColon();
            String ap = colon < 0 ? calledStation : calledStation.substring(0, colon);
            return ap.isBlank() ? null : Sessions.mac(ap); // one way of writing it, as Active sessions does
        }

        /** The SSID after the access point's MAC in Called-Station-Id, as access points send it; {@code null} without. */
        public String ssid() {
            int colon = ssidColon();
            return colon < 0 || colon + 1 >= calledStation.length() ? null : calledStation.substring(colon + 1);
        }

        /** The colon after a MAC written with dashes or none; a MAC written with colons has its SSID after the sixth. */
        private int ssidColon() {
            if (calledStation == null) {
                return -1;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^((?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}):")
                    .matcher(calledStation);
            return m.find() ? m.end(1) : -1;
        }

        /** What Called-Station-Id names: a switch for a wired login, else an access point. */
        public String stationWord() {
            return "Ethernet".equals(nasPortType) ? "switch" : nasPortType != null
                    && !nasPortType.startsWith("Wireless") && ssid() == null ? "device" : "access point";
        }

        /** Whether the request said where the device connected. */
        public boolean where() {
            return (nasPortId != null && !nasPortId.isBlank()) || accessPoint() != null;
        }

        /** A TACACS+ authorization of a command rather than a login. */
        /**
         * The reason for the list's badge: for a command check without "TACACS+ authorization of <command>:", which
         * the row shows under the user already ("denied by show-only of line 16").
         */
        public String reasonShort() {
            if (reason == null || command == null) {
                return reason;
            }
            String prefix = "TACACS+ authorization of " + command + ": ";
            return reason.startsWith(prefix) ? reason.substring(prefix.length()) : reason;
        }

        /** {@code user=…&reason=…}, encoded: the link from a grouped row to each of its attempts. */
        public String eachAttemptQuery() {
            return "user=" + java.net.URLEncoder.encode(user == null ? "" : user, java.nio.charset.StandardCharsets.UTF_8)
                    + (device == null ? "" : "&device=" + java.net.URLEncoder.encode(device,
                            java.nio.charset.StandardCharsets.UTF_8))
                    + (reason == null ? "" : "&reason=" + java.net.URLEncoder.encode(reason,
                            java.nio.charset.StandardCharsets.UTF_8))
                    + (accepted ? "&result=accepted" : "&result=rejected");
        }

        /** What the device got, a session time in hours or minutes: {@code VLAN 130 · Session-Timeout 8 h}. */
        public String replySummaryText() {
            return readable(replySummary);
        }

        /** A reply summary as people read it: its seconds in hours or minutes ({@code Session-Timeout 8 h}). */
        static String readable(String replySummary) {
            if (replySummary == null) {
                return null;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+) s\\b").matcher(replySummary);
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                long sec = Long.parseLong(m.group(1));
                m.appendReplacement(out, sec % 3600 == 0 ? sec / 3600 + " h" : sec % 60 == 0 ? sec / 60 + " min" : sec + " s");
            }
            m.appendTail(out);
            return out.toString();
        }

        public boolean commandCheck() {
            return command != null && !command.equals("shell");
        }

        /** The device logged in with its MAC as user name (MAC authentication). */
        public boolean macLogin() {
            String u = user == null ? "" : user.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
            String d = device == null ? "" : device.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
            return u.length() == 12 && u.equals(d);
        }

        /** What to do next about this reject's reason; {@code null} when there is nothing to add. */
        public String hint() {
            return accepted ? null : hintFor(reason);
        }

        /** The groups with a space after each comma, for the page. */
        public String groupsText() {
            return groups == null ? null : groups.replace(",", ", ");
        }

        /** The time; with its day when it is not today's, so a list over several days is not misread. */
        public String atText() {
            ZoneId zone = Times.zone();
            return at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone)) ? Times.clock(at)
                    : Times.daySeconds(at); // seconds kept: to match a device's own log
        }

        /** {@code 21 Dec 2026 22:10:27}: the panel's full time. */
        public String fullText() {
            return Times.clockOrDay(at); // today's without the date, as every page
        }

        public String dayTimeText() {
            return Times.dayTime(at);
        }

        public boolean tacacs() {
            return "tacacs".equals(protocol);
        }

        public String kind() {
            return tacacs() ? "TACACS+" : "RADIUS";
        }
    }

    /** What to do next about a reject, by its reason (the servers' words, as the log has them). */
    static String hintFor(String reason) {
        if (reason == null) {
            return null;
        }
        String r = reason.toLowerCase(Locale.ROOT);
        if (r.equals("credentials or method rejected")) {
            return "The server rejected it without a more precise reason: most often a wrong password inside an EAP"
                    + " method, or a method the user's store cannot check. Test this login with the same method, or"
                    + " look at the user's other logins for a clearer reason.";
        }
        if (r.startsWith("wrong password")) {
            return "The password did not match the store's. Several in a row from one device often mean an old password"
                    + " saved on it.";
        }
        if (r.startsWith("user not in any store")) {
            return "No identity store of this virtual server knows the name: check its spelling and realm, or which"
                    + " stores the virtual server uses (its Authentication tab).";
        }
        if (r.contains("not allowed for the user's store") || r.contains("which chap needs")
                || r.contains("which ms-chap nee")) {
            return "The store holds the password in a form this method cannot check. Use a method the store supports,"
                    + " or store the password so (the virtual server's Authentication tab).";
        }
        if (r.startsWith("outside login-time")) {
            return "A Login-Time on the user or a group allows logins only at certain hours.";
        }
        if (r.startsWith("usage limit reached")) {
            return "The user used up their time or data for the period; it resets when the period ends.";
        }
        if (r.startsWith("simultaneous-use")) {
            return "The user has as many sessions as allowed: one must end first (Active sessions).";
        }
        if (r.startsWith("identity store unavailable") || r.startsWith("usage counter unavailable")
                || r.startsWith("ip pool unavailable")) {
            return "A database or directory the server needs did not answer: every user of it is rejected until it"
                    + " does. Settings → Connections, and the server's own log.";
        }
        if (r.startsWith("ip pool has no free address") || r.startsWith("no such pool")) {
            return "No address to hand out: the pool is full or missing (the virtual server's pools).";
        }
        if (r.contains("totp") || r.startsWith("no totp code")) {
            return "The one-time code was missing, wrong or used already. With PAP, the code is typed after the"
                    + " password.";
        }
        if (r.startsWith("expired")) {
            return "The account's expiry date has passed.";
        }
        if (r.startsWith("auth-type := reject") || r.startsWith("rejected by a rule")) {
            return "A rule rejects this user on purpose (Auth-Type := Reject, or a TACACS+ rule).";
        }
        if (r.startsWith("realm not known here")) {
            return "The name's realm is neither served here nor proxied: check the realm, or add it (Realms).";
        }
        if (r.startsWith("eap method failed")) {
            return "The EAP conversation failed: often a certificate the device does not trust, or a client certificate"
                    + " the server does not.";
        }
        return null;
    }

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

    /** What happened before one login: rejects of the same user in the hour before it, and its last accept. */
    public record Before(long rejectsInHour, Instant lastAccept) {

        public String lastAcceptText() {
            return lastAccept == null ? "" : Times.clockOrDay(lastAccept);
        }
    }

    /**
     * A page of the log: its rows, whether older ones follow, the last hour's counts, the reasons and NAS clients of
     * the window for the filters; {@code off} without a database, {@code problem} when it cannot be read.
     */
    public record Page(List<Login> logins, boolean more, Counts counts, List<String> reasons, List<String> nasClients,
            boolean off, String problem, long total, Summary summary, Map<Long, Long> repeats, Strip strip,
            List<Group> groups, long groupTotal) {

        public Page(List<Login> logins, boolean more, Counts counts, List<String> reasons, List<String> nasClients,
                boolean off, String problem, long total, Summary summary, Map<Long, Long> repeats, Strip strip,
                List<Group> groups) {
            this(logins, more, counts, reasons, nasClients, off, problem, total, summary, repeats, strip, groups, -1);
        }

        /** Whether more groups follow this page. */
        public boolean moreGroups(int page) {
            return groupTotal > (long) (page + 1) * PAGE;
        }

        public Page(List<Login> logins, boolean more, Counts counts, List<String> reasons, List<String> nasClients,
                boolean off, String problem, long total, Summary summary, Map<Long, Long> repeats) {
            this(logins, more, counts, reasons, nasClients, off, problem, total, summary, repeats, null, List.of());
        }

        public Page(List<Login> logins, boolean more, Counts counts, List<String> reasons, List<String> nasClients,
                boolean off, String problem) {
            this(logins, more, counts, reasons, nasClients, off, problem, -1, null, Map.of());
        }

        public Page(List<Login> logins, boolean more, Counts counts, List<String> reasons, List<String> nasClients,
                boolean off, String problem, long total) {
            this(logins, more, counts, reasons, nasClients, off, problem, total, null, Map.of());
        }

        /** How many rejects of the row's user in the hour up to it, when more than one: an old saved password. */
        public long repeats(long id) {
            Long n = repeats.get(id);
            return n == null ? 0 : n;
        }

        /** The count as a number, {@code 465} or {@code 10,000+}; empty when not counted. */
        public String totalCount() {
            return total < 0 ? "" : total > COUNT_MAX && total == COUNT_MAX + 1 ? String.format(Locale.ROOT, "%,d+", COUNT_MAX)
                    : String.format(Locale.ROOT, "%,d", total);
        }

        /** "12 logins", "10,000+ logins"; empty when not counted. */
        public String totalText() {
            if (total < 0) {
                return "";
            }
            String n = total == COUNT_MAX + 1 ? String.format(Locale.ROOT, "%,d+", COUNT_MAX) : String.format(Locale.ROOT,
                    "%,d", total);
            return n + (total == 1 ? " entry" : " entries");
        }
    }

    /** Counted up to this many, so a wide window stays quick. */
    static final int COUNT_MAX = 10_000;

    private static final String NO_TABLE = "No logins yet: the RADIUS servers create the authentication log's table"
            + " (auth_log) when they first write to it. They write to PostgreSQL with auth.log.sql.url.";

    public Page read(Filter f, ZoneId zone) {
        if (!db.available()) {
            return new Page(List.of(), false, null, List.of(), List.of(), true, null);
        }
        Instant now = Instant.now();
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return new Page(List.of(), false, null, List.of(), List.of(), false, NO_TABLE);
            }
            Columns cols = columns(c);
            Instant since = f.since(now, zone);
            Instant until = f.until(now);
            List<Login> rows = logins(c, cols, f, since, until, PAGE + 1);
            boolean more = rows.size() > PAGE;
            rows = more ? rows.subList(0, PAGE) : rows;
            Counts counts = counts(c, cols, f, since, until);
            // the status line's exact counts where they count the same rows; a narrower filter counted, up to a cap
            boolean any = f.reason().isEmpty() && f.why().isEmpty();
            long total = !any ? total(c, cols, f, since, until)
                    : f.result().isEmpty() ? counts.logins()
                    : f.result().equals("rejected") ? counts.rejected()
                    : f.result().equals("accepted") ? counts.logins() - counts.rejected()
                    : total(c, cols, f, since, until);
            return new Page(rows, more, counts,
                    distinct(c, cols, "reason", f, since, until, "reply = 'Access-Reject'"),
                    distinct(c, cols, "nas", f, since, until, "true"), false, null, total,
                    summary(c, cols, f, since, until), repeats(c, rows), strip(c, cols, f, since, until),
                    f.group() ? groups(c, cols, f, since, until, PAGE) : List.of(),
                    f.group() ? groupCount(c, cols, f, since, until) : -1);
        } catch (SQLException e) {
            db.failed("LoginLog.read", e);
            return new Page(List.of(), false, null, List.of(), List.of(), false, TacacsLog.problem(e));
        }
    }

    /** The rows to export: the filter's, newest first, up to {@code limit}; empty when they cannot be read. */
    public Export export(Filter f, ZoneId zone, int limit) {
        if (!db.available()) {
            return new Export(List.of(), true, null);
        }
        Instant now = Instant.now();
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return new Export(List.of(), false, NO_TABLE);
            }
            return new Export(logins(c, columns(c), f, f.since(now, zone), f.until(now), limit), false, null);
        } catch (SQLException e) {
            db.failed("LoginLog.export", e);
            return new Export(List.of(), false, TacacsLog.problem(e));
        }
    }

    /** The rows of an export; {@code off} without an accounting database, {@code problem} why it could not be read. */
    public record Export(List<Login> rows, boolean off, String problem) {}

    /** The filter's rows as CSV, one a line, the columns named in the first. */
    static String csv(List<Login> rows) {
        StringBuilder out = new StringBuilder("time,user,device,nas,virtual_server,protocol,method,nas_port_type,result,"
                + "reason,store,groups,reply,one_time_code,server_id,command,nas_port_id,called_station_id\r\n");
        for (Login l : rows) {
            out.append(l.at()).append(',').append(TacacsCommands.cell(n(l.user()))).append(',')
                    .append(TacacsCommands.cell(n(l.device()))).append(',').append(TacacsCommands.cell(n(l.nas())))
                    .append(',').append(TacacsCommands.cell(n(l.virtualServer()))).append(',').append(n(l.protocol()))
                    .append(',').append(TacacsCommands.cell(n(l.method()))).append(',')
                    .append(TacacsCommands.cell(n(l.nasPortType()))).append(',')
                    .append(l.accepted() ? "accept" : "reject").append(',').append(TacacsCommands.cell(n(l.reason())))
                    .append(',').append(TacacsCommands.cell(n(l.store()))).append(',')
                    .append(TacacsCommands.cell(n(l.groups()))).append(',')
                    .append(TacacsCommands.cell(n(l.replySummary()))).append(',')
                    .append(l.oneTimeCode() == null ? "" : l.oneTimeCode()).append(',')
                    .append(l.serverId() == null ? "" : l.serverId()).append(',')
                    .append(TacacsCommands.cell(n(l.command()))).append(',')
                    .append(TacacsCommands.cell(n(l.nasPortId()))).append(',')
                    .append(TacacsCommands.cell(n(l.calledStation()))).append("\r\n");
        }
        return out.toString();
    }

    private static String n(String s) {
        return s == null ? "" : s;
    }

    static long total(Connection c, Columns cols, Filter f, Instant since, Instant until) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM (SELECT 1 FROM auth_log" + where
                + " LIMIT " + (COUNT_MAX + 1) + ") t")) {
            st.setQueryTimeout(10);
            bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                return r.getLong(1);
            }
        }
    }

    /** One login, and what came before it; {@code null} when there is none such. */
    public Login one(long id) {
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            try (PreparedStatement st = c.prepareStatement(columns(c).select() + " WHERE id = ?")) {
                st.setQueryTimeout(5);
                st.setLong(1, id);
                try (ResultSet r = st.executeQuery()) {
                    return r.next() ? login(r) : null;
                }
            }
        } catch (SQLException e) {
            db.failed("LoginLog.one", e);
            return null;
        }
    }

    public Before before(Login l) {
        if (!db.available() || l.user() == null) {
            return new Before(0, null);
        }
        try (Connection c = db.connection();
                PreparedStatement st = c.prepareStatement("SELECT count(*) FILTER (WHERE reply = 'Access-Reject'"
                        + " AND authdate >= ?), max(authdate) FILTER (WHERE reply = 'Access-Accept')"
                        + " FROM auth_log WHERE username = ? AND " + columns(c).logins() + " AND authdate < ?")) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(l.at().minus(Duration.ofHours(1))));
            st.setString(2, l.user());
            st.setTimestamp(3, Timestamp.from(l.at()));
            try (ResultSet r = st.executeQuery()) {
                r.next();
                Timestamp last = r.getTimestamp(2);
                return new Before(r.getLong(1), last == null ? null : last.toInstant());
            }
        } catch (SQLException e) {
            db.failed("LoginLog.before", e);
            return new Before(0, null);
        }
    }

    /**
     * Which of the later columns the table has: {@code protocol} and {@code command} (ADR 0058, amended), {@code
     * server_id}, {@code method} and {@code nas_port_type}; {@code decided}: {@code store}, {@code groups} and {@code
     * reply_summary}, added together. A table of an older RADIUS server lacks some; the page shows what there is.
     */
    record Columns(boolean protocol, boolean command, boolean serverId, boolean method, boolean nasPortType,
            boolean decided, boolean oneTimeCode, boolean where) {

        static final Columns ALL = new Columns(true, true, true, true, true, true, true, true);

        /** A table from before {@code nas_port_id} and {@code called_station_id}. */
        Columns(boolean protocol, boolean command, boolean serverId, boolean method, boolean nasPortType,
                boolean decided, boolean oneTimeCode) {
            this(protocol, command, serverId, method, nasPortType, decided, oneTimeCode, false);
        }

        /** Logins only: a TACACS+ authorization has a command. */
        String logins() {
            return command ? "command IS NULL" : "true";
        }

        /** TACACS+ authorizations of a command (not a shell's start): with {@code kind=commands}, the denied ones. */
        String commands() {
            return command ? "command IS NOT NULL AND command <> 'shell'" : "false";
        }

        String select() {
            return "SELECT id, authdate, username, calling_station_id, nas, virtual_server, "
                    + (protocol ? "protocol" : "'radius'") + ", reply, reason, "
                    + (serverId ? "server_id" : "NULL::integer") + ", " + (method ? "method" : "NULL::text") + ", "
                    + (nasPortType ? "nas_port_type" : "NULL::text") + ", "
                    + (decided ? "store, groups, reply_summary" : "NULL::text, NULL::text, NULL::text") + ", "
                    + (oneTimeCode ? "one_time_code" : "NULL::boolean") + ", " + (command ? "command" : "NULL::text")
                    + ", " + (where ? "nas_port_id, called_station_id" : "NULL::text, NULL::text") + " FROM auth_log";
        }
    }

    static Columns columns(Connection c) throws SQLException {
        java.util.Set<String> have = new java.util.HashSet<>();
        try (PreparedStatement st = c.prepareStatement("SELECT attname FROM pg_attribute WHERE attrelid ="
                + " to_regclass('auth_log') AND attnum > 0 AND NOT attisdropped")) {
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    have.add(r.getString(1));
                }
            }
        }
        return new Columns(have.contains("protocol"), have.contains("command"), have.contains("server_id"),
                have.contains("method"), have.contains("nas_port_type"),
                have.contains("store") && have.contains("groups") && have.contains("reply_summary"),
                have.contains("one_time_code"), have.contains("nas_port_id") && have.contains("called_station_id"));
    }

    static List<Login> logins(Connection c, Columns cols, Filter f, Instant since, Instant until, int limit)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(cols, f, since, until, args);
        if (f.before() != null) {
            // older than the last row shown, by its time and then its number (keyset paging)
            where += " AND (authdate, id) < (SELECT authdate, id FROM auth_log WHERE id = ?)";
            args.add(f.before());
        }
        try (PreparedStatement st = c.prepareStatement(cols.select() + where + " ORDER BY authdate DESC, id DESC LIMIT ?")) {
            st.setQueryTimeout(10);
            int i = bind(st, args);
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

    /**
     * {@code WHERE …} for {@code f} between {@code since} and {@code until}, its values added to {@code args}: logins only
     * (not TACACS+ commands); a search matches the user, or the device's MAC however it is written.
     */
    static String where(Columns cols, Filter f, Instant since, Instant until, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE " + (f.kind().equals("commands") ? cols.commands() : cols.logins())
                + " AND authdate >= ? AND authdate < ?");
        args.add(Timestamp.from(since));
        args.add(Timestamp.from(until));
        if (!f.q().isEmpty()) {
            whereSearched(w, cols, f.q(), args);
        }
        whereIs(w, "virtual_server", f.vs(), args);
        whereIs(w, "nas", f.nas(), args);
        whereKind(w, cols, f.kind(), args);
        if (f.result().equals("without-code")) {
            // accepted without a one-time code; a log from before the column says nothing about codes
            w.append(cols.oneTimeCode() ? " AND reply = 'Access-Accept' AND one_time_code = false" : " AND false");
        } else if (!f.result().isEmpty()) {
            whereIs(w, "reply", f.result().equals("rejected") ? "Access-Reject" : "Access-Accept", args);
        }
        whereIs(w, "reason", f.reason(), args);
        if (cols.decided()) {
            whereDecided(w, f, args);
        }
        whereIs(w, "username", f.user(), args); // one user exactly, not every name that holds the word
        whereIs(w, "calling_station_id", f.device(), args); // one device exactly: a group's attempts
        if (cols.where()) {
            whereIs(w, SSID, f.ssid(), args);
        } else if (!f.ssid().isEmpty()) {
            w.append(" AND false");
        }
        switch (f.why()) { // the reasons as the servers word them
            case "password" -> w.append(" AND reply = 'Access-Reject' AND reason LIKE 'wrong password%'");
            case "unknown" -> w.append(" AND reply = 'Access-Reject' AND reason LIKE 'user not in any store%'");
            default -> {
                // any
            }
        }
        return w.toString();
    }

    /** {@code column} is {@code value} exactly; an empty value asks for nothing. */
    private static void whereIs(StringBuilder w, String column, String value, List<Object> args) {
        if (!value.isEmpty()) {
            w.append(" AND ").append(column).append(" = ?");
            args.add(value);
        }
    }

    /**
     * The search: the user, the device's MAC however written, where it connected (the SSID or the switch port) and the
     * groups it matched, so a group's logins are found by its name.
     */
    private static void whereSearched(StringBuilder w, Columns cols, String q, List<Object> args) {
        w.append(" AND (username ILIKE ?");
        args.add(like(q));
        String mac = q.toLowerCase(Locale.ROOT).replaceAll("[^0-9a-f]", "");
        if (mac.length() >= 4 && mac.length() <= 12 && q.matches("[0-9A-Fa-f:.\\- ]+")) {
            w.append(" OR lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g')) LIKE ?");
            args.add("%" + mac + "%");
        }
        if (cols.where()) {
            w.append(" OR called_station_id ILIKE ? OR nas_port_id ILIKE ?");
            args.add(like(q));
            args.add(like(q));
        }
        if (cols.decided()) {
            w.append(" OR groups ILIKE ?");
            args.add(like(q));
        }
        w.append(")");
    }

    /** How the device connected, or the protocol it was; a log without the column cannot say. */
    private static void whereKind(StringBuilder w, Columns cols, String kind, List<Object> args) {
        switch (kind) {
            case "", "commands" -> {
                // any login; the commands are a table's rows of their own
            }
            case "wifi" -> wherePort(w, cols, "Wireless-802.11", args);
            case "wired" -> wherePort(w, cols, "Ethernet", args);
            case "virtual" -> wherePort(w, cols, "Virtual", args);
            case "mac" -> // the device's MAC as its user name: MAC authentication
                w.append(" AND length(regexp_replace(username, '[^0-9A-Fa-f]', '', 'g')) = 12"
                        + " AND lower(regexp_replace(username, '[^0-9A-Fa-f]', '', 'g'))"
                        + " = lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g'))");
            default -> {
                if (cols.protocol()) {
                    whereIs(w, "protocol", kind, args);
                } else if (kind.equals("tacacs")) {
                    w.append(" AND false"); // an older log marks no TACACS+ row
                }
            }
        }
    }

    private static void wherePort(StringBuilder w, Columns cols, String type, List<Object> args) {
        if (cols.nasPortType()) {
            whereIs(w, "nas_port_type", type, args);
        } else {
            w.append(" AND false"); // an older log does not say
        }
        if (cols.protocol()) {
            w.append(" AND protocol = 'radius'");
        }
    }

    /** The Authorization tab's rows: one group exactly, and what they were sent back exactly, the address left out. */
    private static void whereDecided(StringBuilder w, Filter f, List<Object> args) {
        if (f.inGroup().equals(Filter.NONE)) {
            w.append(" AND (groups IS NULL OR groups = '')");
        } else {
            whereIs(w, "groups", f.inGroup(), args);
        }
        String shown = "coalesce(regexp_replace(coalesce(reply_summary, ''), '( · )?IP [0-9a-fA-F.:]+', ''), '')";
        if (f.gave().equals(Filter.NONE)) {
            w.append(" AND " + shown + " = ''");
        } else {
            whereIs(w, shown, f.gave(), args);
        }
    }

    private static String like(String q) {
        return "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static int bind(PreparedStatement st, List<Object> args) throws SQLException {
        int i = 1;
        for (Object a : args) {
            if (a instanceof Timestamp t) {
                st.setTimestamp(i++, t);
            } else if (a instanceof Long l) {
                st.setLong(i++, l);
            } else {
                st.setString(i++, String.valueOf(a));
            }
        }
        return i;
    }

    private static Login login(ResultSet r) throws SQLException {
        return new Login(r.getLong(1), r.getTimestamp(2).toInstant(), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), r.getString(7), "Access-Accept".equals(r.getString(8)), r.getString(9),
                r.getObject(10) == null ? null : r.getInt(10), r.getString(11), r.getString(12), r.getString(13),
                r.getString(14), r.getString(15), r.getObject(16) == null ? null : r.getBoolean(16), r.getString(17),
                r.getString(18), r.getString(19));
    }

    /** The last hour's counts, of one virtual server when given. */
    static Counts counts(Connection c, Columns cols, Instant now, String vs) throws SQLException {
        return counts(c, cols, now.minus(Duration.ofHours(1)), now, vs);
    }

    /** The counts from {@code since} to {@code until}, its rejects compared with as long a time before. */
    static Counts counts(Connection c, Columns cols, Instant since, Instant until, String vs) throws SQLException {
        return counts(c, cols, new Filter("", vs, "", "", "", "", "hour", null, null, null), since, until);
    }

    /**
     * The counts from {@code since} to {@code until} of the rows {@code f} chooses by search, virtual server, NAS and
     * kind (not by result or reason: the tiles count both), its rejects compared with as long a time before.
     */
    static Counts counts(Connection c, Columns cols, Filter f, Instant since, Instant until) throws SQLException {
        Filter rows = f.anyResult();
        Duration span = Duration.between(since, until).isNegative() ? Duration.ZERO : Duration.between(since, until);
        long logins;
        long rejected;
        long before;
        long loginsBefore;
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(since), Timestamp.from(since), Timestamp.from(since),
                Timestamp.from(since)));
        String where = where(cols, rows, since.minus(span), until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FILTER (WHERE authdate >= ?),"
                + " count(*) FILTER (WHERE authdate >= ? AND reply = 'Access-Reject'),"
                + " count(*) FILTER (WHERE authdate < ? AND reply = 'Access-Reject'),"
                + " count(*) FILTER (WHERE authdate < ?) FROM auth_log" + where)) {
            st.setQueryTimeout(10);
            bind(st, args);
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
        String topWhere = where(cols, rows, since, until, topArgs);
        try (PreparedStatement st = c.prepareStatement("SELECT reason, count(*) FROM auth_log" + topWhere
                + " AND reply = 'Access-Reject' AND reason IS NOT NULL GROUP BY reason ORDER BY count(*) DESC, reason"
                + " LIMIT 1")) {
            st.setQueryTimeout(10);
            bind(st, topArgs);
            try (ResultSet r = st.executeQuery()) {
                if (r.next()) {
                    top = r.getString(1);
                    topCount = r.getLong(2);
                }
            }
        }
        return new Counts(logins, rejected, before, top, topCount, loginsBefore);
    }

    /** The session an accepted login started: its key, whether it is still open, and how it ended. */
    public record SessionOf(String key, boolean open, Instant stopped, String ending) {

        public String stoppedText() {
            return stopped == null ? "" : Times.clockOrDay(stopped);
        }
    }

    /**
     * The session an accepted login started (its user's and device's, starting within ten minutes after it), else the
     * user's session open now; {@code null} when none is kept.
     */
    public SessionOf sessionOf(Login l) {
        if (!db.available() || l.user() == null) {
            return null;
        }
        String device = l.device() == null ? "" : " AND lower(regexp_replace(calling_station_id, '[^0-9A-Fa-f]', '', 'g'))"
                + " = lower(regexp_replace(?, '[^0-9A-Fa-f]', '', 'g'))";
        try (Connection c = db.connection();
                PreparedStatement st = c.prepareStatement("SELECT session_key::text, stopped_at, close_cause,"
                        + " terminate_cause FROM accounting_session WHERE user_name = ?" + device
                        + " AND ((started_at >= ? AND started_at < ?) OR stopped_at IS NULL)"
                        + " ORDER BY (started_at >= ? AND started_at < ?) DESC, started_at DESC NULLS LAST LIMIT 1")) {
            st.setQueryTimeout(5);
            int i = 1;
            st.setString(i++, l.user());
            if (l.device() != null) {
                st.setString(i++, l.device());
            }
            Timestamp from = Timestamp.from(l.at().minusSeconds(60));
            Timestamp to = Timestamp.from(l.at().plusSeconds(600));
            st.setTimestamp(i++, from);
            st.setTimestamp(i++, to);
            st.setTimestamp(i++, from);
            st.setTimestamp(i, to);
            try (ResultSet r = st.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                Timestamp stopped = r.getTimestamp(2);
                String ending = null;
                if (stopped != null) {
                    int cause = r.getInt(3);
                    Integer term = (Integer) r.getObject(4, Integer.class);
                    ending = cause == VirtualServerAccounting.IDLE_TIMEOUT ? "Stop lost"
                            : cause == VirtualServerAccounting.NAS_RESTART ? "NAS restart"
                            : cause == VirtualServerAccounting.OPERATOR ? "Closed by an operator"
                            : term == null ? "Stop" : TerminateCauses.cause(term);
                }
                return new SessionOf(r.getString(1), stopped == null, stopped == null ? null : stopped.toInstant(),
                        ending);
            }
        } catch (SQLException e) {
            db.failed("LoginLog.sessionOf", e);
            return null; // no sessions table, or no answer: no link
        }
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

        /** A bar's height in the strip's 30 units, at least 4 when it has any: a few rejects are still seen. */
        public long height(long n) {
            return n == 0 || max == 0 ? 0 : Math.max(4, Math.round(30.0 * n / max));
        }

        public boolean isEmpty() {
            return max == 0;
        }
    }

    /** How many slices a window is cut into: 5 minutes of the last hour, hours of today, 6 hours of 7 days. */
    static Duration slice(Filter f, Instant since, Instant until) {
        Duration span = Duration.between(since, until);
        return switch (f.window()) {
            case "hour" -> Duration.ofMinutes(5);
            case "today" -> Duration.ofHours(1);
            case "7d" -> Duration.ofHours(6);
            default -> span.dividedBy(24).isZero() ? Duration.ofMinutes(1) : span.dividedBy(24);
        };
    }

    /** The filter's logins over its window, accepted and rejected per slice: one query. */
    static Strip strip(Connection c, Columns cols, Filter f, Instant since, Instant until) throws SQLException {
        Duration slice = slice(f, since, until);
        int n = (int) Math.max(1, Math.min(200, (Duration.between(since, until).toMillis() + slice.toMillis() - 1)
                / slice.toMillis()));
        long[][] counts = new long[n][2];
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(since)));
        String where = where(cols, f.anyResult(), since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT floor(extract(epoch FROM authdate - ?) * 1000 / "
                + slice.toMillis() + ")::int, count(*) FILTER (WHERE reply = 'Access-Accept'),"
                + " count(*) FILTER (WHERE reply = 'Access-Reject') FROM auth_log" + where + " GROUP BY 1")) {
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

    /** How many groups the filter's logins make (up to {@link #COUNT_MAX}). */
    static long groupCount(Connection c, Columns cols, Filter f, Instant since, Instant until) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM (SELECT 1 FROM auth_log" + where
                + " GROUP BY username, calling_station_id, reply, reason LIMIT " + (COUNT_MAX + 1) + ") g")) {
            st.setQueryTimeout(10);
            bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                return r.next() ? r.getLong(1) : -1;
            }
        }
    }

    /** The filter's logins grouped by user, device, result and reason, most repeats (or the newest) first: a page. */
    static List<Group> groups(Connection c, Columns cols, Filter f, Instant since, Instant until, int limit)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(cols, f, since, until, args);
        List<long[]> ids = new ArrayList<>();
        List<Instant> firsts = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT (array_agg(id ORDER BY authdate DESC, id DESC))[1], count(*),"
                + " min(authdate) FROM auth_log" + where
                + " GROUP BY username, calling_station_id, reply, reason ORDER BY "
                + (f.groupSort().equals("last") ? "max(authdate) DESC" : "count(*) DESC, max(authdate) DESC")
                + " LIMIT ? OFFSET ?")) {
            st.setQueryTimeout(10);
            int i = bind(st, args);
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

    /** One line of the summary: what, how many rejects, and the filters that list them. */
    public record Top(String label, long count, Map<String, String> filter) {}

    /** The rejects of the rows chosen, by reason, by where (SSID, port or NAS client) and by who: top five each. */
    public record Summary(List<Top> reasons, List<Top> places, List<Top> who) {

        public boolean isEmpty() {
            return reasons.isEmpty();
        }
    }

    static final String SSID = "substring(called_station_id from"
            + " '^(?:(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|[0-9A-Fa-f]{12}):(.+)$')";

    static Summary summary(Connection c, Columns cols, Filter f, Instant since, Instant until) throws SQLException {
        Filter rejects = new Filter(f.q(), f.vs(), f.nas(), f.kind(), "rejected", f.reason(), f.window(), f.from(),
                f.to(), null, f.why(), f.ssid(), f.user(), false, f.device(), "", 0, f.inGroup(), f.gave());
        List<Top> reasons = new ArrayList<>();
        for (String[] r : top(c, cols, rejects, since, until, "reason, NULL, NULL", "reason IS NOT NULL")) {
            reasons.add(new Top(r[0], Long.parseLong(r[3]), Map.of("result", "rejected", "reason", r[0])));
        }
        List<Top> places = new ArrayList<>();
        // where: the SSID, else the switch port, else the NAS client: what an engineer walks to
        // grouped by what the line shows: an SSID once, however many access points and ports carry it
        for (String[] r : top(c, cols, rejects, since, until, cols.where()
                        ? "coalesce('SSID ' || " + SSID + ", nas_port_id, nas), " + SSID + ", CASE WHEN " + SSID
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

    /** The five largest groups of {@code columns} (three expressions) among {@code f}'s rows, with their counts. */
    private static List<String[]> top(Connection c, Columns cols, Filter f, Instant since, Instant until,
            String columns, String also) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT " + columns + ", count(*) FROM auth_log" + where
                + " AND " + also + " GROUP BY 1, 2, 3 ORDER BY 4 DESC, 1 LIMIT 3")) {
            st.setQueryTimeout(10);
            bind(st, args);
            List<String[]> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new String[] {r.getString(1), r.getString(2), r.getString(3), Long.toString(r.getLong(4))});
                }
            }
            return out;
        }
    }

    /**
     * For each rejected row of the page with a user, how many rejects that user had in the hour up to it: more than
     * one often means an old password saved on a device. One query for the page.
     */
    private static boolean hasCommand(List<Login> rows) {
        return rows.stream().anyMatch(l -> l.command() != null);
    }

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
    static List<String> distinct(Connection c, Columns cols, String column, Filter f, Instant since, Instant until,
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
