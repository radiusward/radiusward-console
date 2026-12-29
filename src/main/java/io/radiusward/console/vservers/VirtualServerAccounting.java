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
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A virtual server's Accounting tab (the mockup vserver-acct.html): how fresh its records are in the PostgreSQL sink,
 * its open sessions, today's ended ones by how they ended, and its last hour's logins. Read-only, from the RADIUS
 * servers' PostgreSQL.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class VirtualServerAccounting {

    /** How the sink records a session closed without a Stop of its own: by Accounting-On/Off, or by the idle sweep. */
    static final int NAS_RESTART = 2;
    static final int IDLE_TIMEOUT = 3;
    /** Closed by an operator: its NAS no longer had it (ADR 0082). */
    static final int OPERATOR = 4;

    @Inject
    AccountingDatabase db;

    /**
     * What the tab shows; {@code newest} {@code null} when it has no record; {@code logins} {@code null} without the
     * authentication log; {@code off} without a database, {@code problem} when it cannot be read.
     */
    public record Facts(Instant newest, long active, long endedToday, long byStop, long byIdle, long byRestart,
            LoginStatistics.Counts logins, boolean off, String problem) {

        public String newestText() {
            if (newest == null) {
                return null;
            }
            long s = Math.max(0, java.time.Duration.between(newest, Instant.now()).getSeconds());
            return s < 60 ? s + " s ago" : s < 3600 ? s / 60 + " min ago" : s < 86_400 ? s / 3600 + " h ago"
                    : Times.dayTime(newest);
        }

        public String stopShare() {
            return share(byStop);
        }

        /** Today's endings that were a Stop lost, in % ({@code 18}); 0 without any. */
        public long idlePercent() {
            return endedToday == 0 ? 0 : Math.round(100.0 * byIdle / endedToday);
        }

        /** The last hour's logins rejected, in % ({@code 53}); 0 without any. */
        public long rejectedPercent() {
            return logins == null || logins.logins() == 0 ? 0 : Math.round(100.0 * logins.rejected() / logins.logins());
        }

        public String restartShare() {
            return share(byRestart);
        }

        private String share(long n) {
            return endedToday == 0 ? "0" : String.format(Locale.ROOT, "%.0f", 100.0 * n / endedToday);
        }
    }

    /** One row of the list: how a virtual server is doing now. */
    public record Health(long online, long loginsHour, long rejectedHour) {

        /** {@code 53 % rejected}; empty without logins. */
        public String rejectedText() {
            return loginsHour == 0 ? "" : Math.round(100.0 * rejectedHour / loginsHour) + " % rejected";
        }

        /** {@code 53 %}; empty without logins. */
        public String rejectedShare() {
            return loginsHour == 0 ? "" : Math.round(100.0 * rejectedHour / loginsHour) + " %";
        }

        /** A reject rate worth a look: a quarter or more of at least ten logins. */
        public boolean rejectsHigh() {
            return loginsHour >= 10 && rejectedHour * 4 >= loginsHour;
        }
    }

    /** How far back the Authorization tab looks at what logins got. */
    static final int GIVEN_DAYS = 7;

    /**
     * What a group's logins were sent back, as the authentication log recorded it (the servers summarize VLAN,
     * Session-Timeout, Filter-Id and the address): {@code groups} empty for users in no group; {@code pooled} when they
     * were given addresses; {@code users} how many users got exactly this.
     */
    public record Given(String groups, String vlan, long sessionSeconds, String filter, String speed, boolean pooled,
            long users, Instant last, String reply, String user) {

        /** {@code 8 h}, {@code 1 h 30 m}, {@code 45 m}; empty without one. */
        public String sessionText() {
            if (sessionSeconds < 0) {
                return "";
            }
            long h = sessionSeconds / 3600;
            long m = sessionSeconds % 3600 / 60;
            long s = sessionSeconds % 60;
            return h > 0 ? h + " h" + (m > 0 ? " " + m + " m" : "") : m > 0 ? m + " m" + (s > 0 ? " " + s + " s" : "")
                    : s + " s";
        }

        public String lastText() {
            return Times.clockOrDay(last);
        }

        /** The Login log's accepted logins that got exactly this row: its group and its reply ("-": none of either). */
        public String loginsQuery(String virtualServer) {
            return "vs=" + enc(virtualServer) + "&result=accepted&window=7d&ingroup="
                    + enc(groups.isEmpty() ? LoginFilter.NONE : groups) + "&gave="
                    + enc(reply.isEmpty() ? LoginFilter.NONE : reply) + (user.isEmpty() ? "" : "&user=" + enc(user));
        }

        /** One person's row: named, so four rows "in no group" can be told apart. */
        public boolean onePerson() {
            return users == 1 && !user.isEmpty();
        }

        private static String enc(String s) {
            return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    /** Parses a reply summary as the servers write it ({@code VLAN 130 · Session-Timeout 28800 s · Filter-Id x}). */
    static Given given(String groups, String summary, boolean pooled, long users, Instant last) {
        return given(groups, summary, pooled, users, last, "");
    }

    static Given given(String groups, String summary, boolean pooled, long users, Instant last, String user) {
        String vlan = "";
        long seconds = -1;
        String filter = "";
        String speed = ""; // "10 Mbit/s down, 2 Mbit/s up" (WISPr, Huawei), or MikroTik's "Rate-Limit 2M/10M"
        for (String part : summary == null ? new String[0] : summary.split(" · ")) {
            if (part.startsWith("VLAN ")) {
                vlan = part.substring(5);
            } else if (part.startsWith("Session-Timeout ") && part.endsWith(" s")) {
                try {
                    seconds = Long.parseLong(part.substring(16, part.length() - 2));
                } catch (NumberFormatException e) {
                    seconds = -1;
                }
            } else if (part.startsWith("Filter-Id ")) {
                filter = part.substring(10);
            } else if (part.startsWith("Speed ")) {
                speed = part.substring(6);
            } else if (part.startsWith("Rate-Limit ")) {
                speed = part;
            }
        }
        String reply = summary == null ? "" : summary.replaceAll("( · )?IP [0-9a-fA-F.:]+", "").strip();
        return new Given(groups == null ? "" : groups, vlan, seconds, filter, speed, pooled, users, last, reply,
                user == null ? "" : user);
    }

    /**
     * What its accepted logins of the last {@link #GIVEN_DAYS} days were sent back, by group: one row per group and
     * reply, the addresses left out (each user gets another); most users first. Empty without the log or its columns.
     */
    public List<Given> given(String virtualServer) {
        List<Given> out = new ArrayList<>();
        if (!db.available()) {
            return out;
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return out;
            }
            try (PreparedStatement st = c.prepareStatement("SELECT coalesce(groups, ''),"
                    + " nullif(regexp_replace(coalesce(reply_summary, ''), '( · )?IP [0-9a-fA-F.:]+', ''), ''),"
                    + " bool_or(reply_summary LIKE '%IP %'), count(DISTINCT username), max(authdate), min(username)"
                    + " FROM auth_log"
                    + " WHERE reply = 'Access-Accept' AND virtual_server = ? AND authdate >= ?"
                    + " GROUP BY 1, 2 ORDER BY 4 DESC, 1 LIMIT 50")) {
                st.setQueryTimeout(10);
                st.setString(1, virtualServer);
                st.setTimestamp(2, Timestamp.from(Instant.now().minusSeconds(GIVEN_DAYS * 86_400L)));
                try (ResultSet r = st.executeQuery()) {
                    while (r.next()) {
                        out.add(given(r.getString(1), r.getString(2), r.getBoolean(3), r.getLong(4),
                                r.getTimestamp(5).toInstant(), r.getLong(4) == 1 ? r.getString(6) : ""));
                    }
                }
            }
        } catch (SQLException e) {
            db.failed("VirtualServerAccounting.given", e);
            return List.of(); // an older log without groups or replies: nothing to show
        }
        return out;
    }

    /** How far back a user's last reply is looked for. */
    static final int USER_DAYS = 30;

    /**
     * One user's last accepted login here, as the authentication log recorded it: what it was sent back ({@code
     * given}), its address when it got one, where and when; {@code null} when none in {@link #USER_DAYS} days.
     */
    public record UserGiven(Given given, String address, String nas, Instant at) {

        public String atText() {
            return Times.clockOrDay(at);
        }
    }

    public UserGiven lastGiven(String virtualServer, String user) {
        if (!db.available() || user == null || user.isBlank()) {
            return null;
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return null;
            }
            try (PreparedStatement st = c.prepareStatement("SELECT groups, reply_summary, nas, authdate FROM auth_log"
                    + " WHERE reply = 'Access-Accept' AND virtual_server = ? AND username = ? AND authdate >= ?"
                    + " ORDER BY authdate DESC, id DESC LIMIT 1")) {
                st.setQueryTimeout(10);
                st.setString(1, virtualServer);
                st.setString(2, user.strip());
                st.setTimestamp(3, Timestamp.from(Instant.now().minusSeconds(USER_DAYS * 86_400L)));
                try (ResultSet r = st.executeQuery()) {
                    if (!r.next()) {
                        return null;
                    }
                    String summary = r.getString(2);
                    java.util.regex.Matcher ip = summary == null ? null
                            : java.util.regex.Pattern.compile("IP ([0-9a-fA-F.:]+)").matcher(summary);
                    String address = ip != null && ip.find() ? ip.group(1) : "";
                    Instant at = r.getTimestamp(4).toInstant();
                    return new UserGiven(given(r.getString(1), summary, !address.isEmpty(), 1, at), address,
                            r.getString(3), at);
                }
            }
        } catch (SQLException e) {
            db.failed("VirtualServerAccounting.lastGiven", e);
            return null;
        }
    }

    /** Every virtual server's health by its name, in two grouped queries; empty without the database. */
    public Map<String, Health> health() {
        Map<String, Health> out = new HashMap<>();
        if (!db.available()) {
            return out;
        }
        try (Connection c = db.connection()) {
            Map<String, Long> online = new HashMap<>();
            if (TacacsLog.exists(c, "accounting_session")) {
                try (PreparedStatement st = c.prepareStatement("SELECT virtual_server, count(*) FROM accounting_session"
                        + " WHERE stopped_at IS NULL GROUP BY virtual_server")) {
                    st.setQueryTimeout(10);
                    try (ResultSet r = st.executeQuery()) {
                        while (r.next()) {
                            online.put(r.getString(1), r.getLong(2));
                        }
                    }
                }
            }
            Map<String, long[]> logins = new HashMap<>();
            if (TacacsLog.exists(c, "auth_log")) {
                try (PreparedStatement st = c.prepareStatement("SELECT virtual_server, count(*),"
                        + " count(*) FILTER (WHERE reply <> 'Access-Accept') FROM auth_log"
                        + " WHERE " + LoginColumns.of(c).logins() + " AND authdate >= ? GROUP BY virtual_server")) {
                    st.setQueryTimeout(10);
                    st.setTimestamp(1, Timestamp.from(Instant.now().minusSeconds(3600)));
                    try (ResultSet r = st.executeQuery()) {
                        while (r.next()) {
                            logins.put(r.getString(1), new long[] {r.getLong(2), r.getLong(3)});
                        }
                    }
                }
            }
            java.util.Set<String> names = new java.util.HashSet<>(online.keySet());
            names.addAll(logins.keySet());
            for (String n : names) {
                long[] l = logins.getOrDefault(n, new long[2]);
                out.put(n == null ? "default" : n, new Health(online.getOrDefault(n, 0L), l[0], l[1]));
            }
        } catch (SQLException e) {
            db.failed("VirtualServerAccounting.health", e);
            return Map.of();
        }
        return out;
    }

    public Facts read(String virtualServer, ZoneId zone) {
        if (!db.available()) {
            return new Facts(null, 0, 0, 0, 0, 0, null, true, null);
        }
        Instant now = Instant.now();
        Instant midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        try (Connection c = db.connection()) {
            Facts sessions = TacacsLog.exists(c, "accounting_session")
                    ? sessions(c, virtualServer, midnight)
                    : new Facts(null, 0, 0, 0, 0, 0, null, false, null);
            LoginStatistics.Counts logins = TacacsLog.exists(c, "auth_log")
                    ? LoginStatistics.counts(c, LoginColumns.of(c), now, virtualServer)
                    : null;
            return new Facts(sessions.newest(), sessions.active(), sessions.endedToday(), sessions.byStop(),
                    sessions.byIdle(), sessions.byRestart(), logins, false, null);
        } catch (SQLException e) {
            db.failed("VirtualServerAccounting.read", e);
            return new Facts(null, 0, 0, 0, 0, 0, null, false, Sessions.problem(e));
        }
    }

    static Facts sessions(Connection c, String virtualServer, Instant midnight) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT max(last_received_at),"
                + " count(*) FILTER (WHERE stopped_at IS NULL),"
                + " count(*) FILTER (WHERE stopped_at >= ?),"
                + " count(*) FILTER (WHERE stopped_at >= ? AND close_cause = " + IDLE_TIMEOUT + "),"
                + " count(*) FILTER (WHERE stopped_at >= ? AND close_cause = " + NAS_RESTART + ")"
                + " FROM accounting_session WHERE virtual_server = ?")) {
            st.setQueryTimeout(10);
            Timestamp since = Timestamp.from(midnight);
            st.setTimestamp(1, since);
            st.setTimestamp(2, since);
            st.setTimestamp(3, since);
            st.setString(4, virtualServer);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                Timestamp newest = r.getTimestamp(1);
                long ended = r.getLong(3);
                long idle = r.getLong(4);
                long restart = r.getLong(5);
                return new Facts(newest == null ? null : newest.toInstant(), r.getLong(2), ended,
                        ended - idle - restart, idle, restart, null, false, null);
            }
        }
    }
}
