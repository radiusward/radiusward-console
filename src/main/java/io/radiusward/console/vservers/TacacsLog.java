/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.accounting.AccountingDatabase;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The TACACS+ command log and today's counts (the mockup tacacs.html), read from the RADIUS servers' PostgreSQL
 * (notes/architecture.md 1.13): what ran from the sink's {@code tacacs_accounting}, logins and denied commands from the
 * authentication log ({@code auth_log}, its {@code protocol} and {@code command} columns).
 */
@ApplicationScoped
public class TacacsLog {

    @Inject
    AccountingDatabase db;

    /** One command: when, who, on which device from where, at which privilege, and whether it ran or was denied. */
    public record Command(Instant at, String user, String device, String from, Integer privilege, String command,
            boolean ran, String reason) {

        /** The time; with its day when it is not today's, so a list under "today" is not misread. */
        public String atText() {
            java.time.ZoneId zone = Times.zone();
            return at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone)) ? Times.clock(at)
                    : Times.dayTime(at);
        }
    }

    /** Today's counts (since midnight where the viewer is): admin logins and commands. */
    /** {@code withoutCode}: accepted logins that gave no one-time code; {@code null} when the log does not say. */
    public record Counts(long logins, long rejectedLogins, long ran, long denied, Long withoutCode) {}

    /** The log: the latest commands and today's counts; {@code problem} when it cannot be read, {@code off} without a database. */
    public record Log(List<Command> commands, Counts counts, boolean off, String problem) {}

    /**
     * The latest {@code limit} commands and today's counts, of {@code virtualServer} only when given; device ids named
     * by {@code devices} (the TACACS+ NAS entries' names).
     */
    public Log read(int limit, String virtualServer, Collection<String> devices, ZoneId zone) {
        if (!db.available()) {
            return new Log(List.of(), null, true, null);
        }
        Map<Integer, String> names = new HashMap<>();
        devices.forEach(n -> names.put(fnv1a(n), n));
        String vs = virtualServer == null || virtualServer.isEmpty() ? null : virtualServer;
        Instant midnight = Instant.now().atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
        try (Connection c = db.connection()) {
            List<Command> out = new ArrayList<>();
            boolean sink = exists(c, "tacacs_accounting");
            boolean authLog = exists(c, "auth_log");
            if (!sink && !authLog) {
                return new Log(List.of(), null, false, "No TACACS+ commands yet: the sink (tacacs_accounting) and the"
                        + " authentication log in PostgreSQL (auth_log) create their tables when they first write.");
            }
            if (sink) {
                out.addAll(ran(c, limit, vs, names));
            }
            if (authLog) {
                out.addAll(denied(c, limit, vs));
            }
            out.sort(Comparator.comparing(Command::at).reversed());
            return new Log(List.copyOf(out.subList(0, Math.min(limit, out.size()))),
                    counts(c, midnight, vs, sink, authLog), false,
                    sink ? authLog ? null : "Denied commands and logins need the authentication log in PostgreSQL"
                            + " (auth.log.sql.url on the RADIUS servers)."
                            : "Commands that ran need the PostgreSQL sink (tacacs_accounting).");
        } catch (SQLException e) {
            db.failed("TacacsLog.read", e);
            return new Log(List.of(), null, false, problem(e));
        }
    }

    /** What the sink's TACACS+ accounting says ran: each command's STOP record. */
    static List<Command> ran(Connection c, int limit, String vs, Map<Integer, String> names) throws SQLException {
        String sql = "SELECT committed_at, user_name, device_id, remote_address, port, privilege_level, cmd, arguments"
                + " FROM tacacs_accounting WHERE record = 'stop' AND cmd IS NOT NULL AND cmd <> ''"
                + (vs == null ? "" : " AND virtual_server = ?") + " ORDER BY committed_at DESC LIMIT ?";
        List<Command> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            int i = 1;
            if (vs != null) {
                st.setString(i++, vs);
            }
            st.setInt(i, limit);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int device = r.getInt(3);
                    out.add(new Command(r.getTimestamp(1).toInstant(), r.getString(2),
                            names.getOrDefault(device, "#" + device), from(r.getString(4), r.getString(5)),
                            r.getInt(6), commandLine(r.getString(7), r.getArray(8)), true, null));
                }
            }
        }
        return out;
    }

    /** What the authentication log says was denied: TACACS+ authorizations of a command, refused. */
    static List<Command> denied(Connection c, int limit, String vs) throws SQLException {
        String sql = "SELECT authdate, username, nas, calling_station_id, command, reason FROM auth_log"
                + " WHERE protocol = 'tacacs' AND command IS NOT NULL AND command <> 'shell'"
                + " AND reply = 'Access-Reject'" + (vs == null ? "" : " AND virtual_server = ?")
                + " ORDER BY authdate DESC LIMIT ?";
        List<Command> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(5);
            int i = 1;
            if (vs != null) {
                st.setString(i++, vs);
            }
            st.setInt(i, limit);
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    String reason = r.getString(6);
                    int colon = reason == null ? -1 : reason.indexOf(": ");
                    out.add(new Command(r.getTimestamp(1).toInstant(), r.getString(2), r.getString(3),
                            r.getString(4) == null ? "" : r.getString(4), null, r.getString(5), false,
                            colon < 0 ? reason : reason.substring(colon + 2)));
                }
            }
        }
        return out;
    }

    /**
     * When each rule last decided a TACACS+ authorization, by its line, since {@code since} (when the rules file in use
     * was loaded: a line of an older file is another rule): the servers write the deciding line into each decision's
     * reason ({@code shell by line 14}, {@code permitted by show-only of line 15}). Empty when the authentication log
     * is not in PostgreSQL or does not answer within a few seconds.
     */
    public Map<Integer, Instant> lastMatched(Instant since) {
        if (!db.available() || since == null) {
            return Map.of();
        }
        try (Connection c = db.connection()) {
            if (!exists(c, "auth_log")) {
                return Map.of();
            }
            return lastMatched(c, since);
        } catch (SQLException e) {
            db.failed("TacacsLog.lastMatched", e);
            return Map.of();
        }
    }

    /** Whether "last matched" can be said: the authentication log is in PostgreSQL. */
    public boolean lastMatchedKnown() {
        if (!db.available()) {
            return false;
        }
        try (Connection c = db.connection()) {
            return exists(c, "auth_log");
        } catch (SQLException e) {
            db.failed("TacacsLog.lastMatchedKnown", e);
            return false;
        }
    }

    static Map<Integer, Instant> lastMatched(Connection c, Instant since) throws SQLException {
        Map<Integer, Instant> out = new HashMap<>();
        try (PreparedStatement st = c.prepareStatement("SELECT substring(reason FROM ' line ([0-9]+)')::int AS line,"
                + " max(authdate) FROM auth_log WHERE protocol = 'tacacs' AND authdate >= ?"
                + " AND reason ~ ' line [0-9]+' GROUP BY 1")) {
            st.setQueryTimeout(3);
            st.setTimestamp(1, java.sql.Timestamp.from(since));
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(r.getInt(1), r.getTimestamp(2).toInstant());
                }
            }
        }
        return out;
    }

    /** Whether {@code table} exists where the user looks (its search path). */
    static boolean exists(Connection c, String table) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            st.setString(1, table);
            try (ResultSet r = st.executeQuery()) {
                return r.next() && r.getBoolean(1);
            }
        }
    }

    static Counts counts(Connection c, Instant since, String vs, boolean sink, boolean authLog) throws SQLException {
        String filter = vs == null ? "" : " AND virtual_server = ?";
        long logins = 0;
        long rejected = 0;
        long denied = 0;
        Long withoutCode = null;
        if (authLog) {
        boolean codes = LoginLog.columns(c).oneTimeCode();
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FILTER (WHERE command IS NULL),"
                + " count(*) FILTER (WHERE command IS NULL AND reply = 'Access-Reject'),"
                + " count(*) FILTER (WHERE command IS NOT NULL AND command <> 'shell' AND reply = 'Access-Reject'),"
                + (codes ? " count(*) FILTER (WHERE command IS NULL AND reply = 'Access-Accept' AND one_time_code = false)"
                        : " NULL::bigint")
                + " FROM auth_log WHERE protocol = 'tacacs' AND authdate >= ?" + filter)) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(since));
            if (vs != null) {
                st.setString(2, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                if (r.next()) {
                    logins = r.getLong(1);
                    rejected = r.getLong(2);
                    denied = r.getLong(3);
                    withoutCode = r.getObject(4) == null ? null : r.getLong(4);
                }
            }
        }
        }
        long ran = 0;
        if (sink) {
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM tacacs_accounting WHERE record = 'stop'"
                + " AND cmd IS NOT NULL AND cmd <> '' AND committed_at >= ?" + filter)) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(since));
            if (vs != null) {
                st.setString(2, vs);
            }
            try (ResultSet r = st.executeQuery()) {
                if (r.next()) {
                    ran = r.getLong(1);
                }
            }
        }
        }
        return new Counts(logins, rejected, ran, denied, withoutCode);
    }

    /** {@code cmd} and its {@code cmd-arg}s, a trailing {@code <cr>} left out, as the device sent them. */
    static String commandLine(String cmd, Array arguments) throws SQLException {
        StringBuilder line = new StringBuilder(cmd);
        if (arguments != null) {
            for (Object a : (Object[]) arguments.getArray()) {
                String s = String.valueOf(a);
                if (s.startsWith("cmd-arg=") && !s.equalsIgnoreCase("cmd-arg=<cr>")) {
                    line.append(' ').append(s.substring("cmd-arg=".length()));
                }
            }
        }
        return line.toString();
    }

    private static String from(String address, String port) {
        String a = address == null ? "" : address;
        return port == null || port.isEmpty() ? a : a.isEmpty() ? port : a + " · " + port;
    }

    /** A NAS entry's id as the RADIUS servers make it from its name (unless it sets its own, nas.<name>.id). */
    static int fnv1a(String name) {
        int h = 0x811c9dc5;
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            h ^= b & 0xFF;
            h *= 0x01000193;
        }
        return h;
    }

    /** In words, for the page: a table or column the console needs and does not find, or the database's reason. */
    static String problem(SQLException e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if ("42P01".equals(e.getSQLState())) {
            return "No TACACS+ commands yet: the sink (tacacs_accounting) and the authentication log in PostgreSQL"
                    + " (auth_log) create their tables when they first write.";
        }
        if ("42703".equals(e.getSQLState())) {
            return "The authentication log is from an older RADIUS server: it needs the protocol and command columns,"
                    + " which a newer one adds.";
        }
        return "The accounting database did not answer: " + m.lines().findFirst().orElse(m);
    }
}
