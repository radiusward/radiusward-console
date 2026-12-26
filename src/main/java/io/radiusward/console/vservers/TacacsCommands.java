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
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The TACACS+ command history (the mockup accounting-tacacs.html): every record the devices sent, as the cluster
 * committed it, from the sink's {@code tacacs_accounting}; searched, filtered and paged by the log position, newest
 * first. Denied commands are not here: a device sends no accounting for a command that never ran (the Login log has
 * them).
 */
@ApplicationScoped
public class TacacsCommands {

    /** Rows on a page; and at most in one CSV export. */
    static final int PAGE = 100;
    static final int EXPORT_MAX = 10_000;

    /**
     * The record filter: {@code ""} one row per command (a task's stop, or its start while it runs; a record without a
     * task as it is), {@code all} every record, else one type.
     */
    static final Set<String> RECORDS = Set.of("all", "start", "stop", "watchdog", "update");
    static final Set<String> WINDOWS = Set.of("today", "7d", "30d", "all", "custom");

    @Inject
    AccountingDatabase db;

    /** What to show: a search over user, command and address; one virtual server, device and record type; a time. */
    /**
     * The commands known to only read or leave a device as it is: looking ({@code show}, {@code display}, {@code
     * dir}), testing reachability ({@code ping}, {@code traceroute}), the terminal and moving between modes ({@code
     * terminal}, {@code enable}, {@code exit}, {@code end}). Every other command counts as a change, so a
     * configuration line nobody listed ({@code interface …}, {@code switchport access vlan …}) is never missed.
     * Matched on the command word ({@code cmd}), in lower case.
     */
    static final List<String> READ_ONLY = List.of("show", "sh", "display", "dis", "dir", "more", "ping", "traceroute",
            "trace", "tracert", "terminal", "term", "enable", "disable", "exit", "end", "quit", "logout", "who", "history",
            "help", "?");

    static boolean changes(String commandWord) {
        return commandWord != null && !commandWord.isEmpty()
                && !READ_ONLY.contains(commandWord.toLowerCase(java.util.Locale.ROOT));
    }

    public record Filter(String q, String vs, String device, String record, String window, Instant from, Instant to,
            Long before, boolean changesOnly) {

        public Filter(String q, String vs, String device, String record, String window, Instant from, Instant to,
                Long before) {
            this(q, vs, device, record, window, from, to, before, false);
        }

        public Filter {
            q = q == null ? "" : q.trim();
            vs = vs == null ? "" : vs.trim();
            device = device == null ? "" : device.trim();
            record = record != null && RECORDS.contains(record) ? record : "";
            window = window != null && WINDOWS.contains(window) ? window : "today";
        }

        Instant since(Instant now, ZoneId zone) {
            return switch (window) {
                case "7d" -> now.minusSeconds(7 * 86_400L);
                case "30d" -> now.minusSeconds(30 * 86_400L);
                case "all" -> Instant.EPOCH;
                case "custom" -> from != null ? from : now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
                default -> now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
            };
        }

        Instant until(Instant now) {
            return "custom".equals(window) && to != null ? to : now.plusSeconds(1);
        }
    }

    /** One record: when it was committed, who, on which device from where, at which privilege, what, and its task. */
    public record Row(long position, Instant at, String user, String device, String virtualServer, String from,
            int privilege, String command, boolean commandLine, String record, String task, Long elapsed) {

        public Row(long position, Instant at, String user, String device, String virtualServer, String from,
                int privilege, String command, boolean commandLine, String record, String task) {
            this(position, at, user, device, virtualServer, from, privilege, command, commandLine, record, task, null);
        }

        /** How long it ran, from the stop's {@code elapsed_time} (seconds); {@code null} when not said. */
        public String elapsedText() {
            return elapsed == null ? null : Sessions.duration(java.time.Duration.ofSeconds(elapsed));
        }

        /** The time, with its day when not today's: as every Accounting tab writes it. */
        public String atText() {
            return Times.clockOrDay(at);
        }

        public String dayTimeText() {
            return Times.dayTime(at);
        }

        /** Whether the command changes the device (configure, write, reload, shutdown…): what an audit looks for. */
        public boolean changes() {
            return commandLine && TacacsCommands.changes(command.split(" ", 2)[0]);
        }
    }

    /** One argument as the device sent it: its name, whether optional ({@code *}), its value. */
    public record Argument(String name, boolean optional, String value) {}

    /** A record of the same task (its start, watchdogs and stop): when, which, and what. */
    public record TaskRecord(long position, Instant at, String record, String command) {

        public String atText() {
            return Times.clock(at);
        }
    }

    /**
     * A record opened: the row, which server took it, how the user logged in (RFC 8907 §5.2: method, type, service),
     * the service, every argument in order, and the task's other records.
     */
    public record Detail(Row row, String eventId, int serverId, String method, String type, String service,
            String serviceArg, List<Argument> arguments, List<TaskRecord> task) {

        /** The arguments as lines, for Copy. */
        public String argumentsText() {
            StringBuilder out = new StringBuilder();
            arguments.forEach(a -> out.append(a.name()).append(a.optional() ? '*' : '=').append(a.value()).append('\n'));
            return out.toString();
        }
    }

    /** The record at log position {@code position}; {@code null} when it is not there or cannot be read. */
    public Detail one(long position, Collection<String> devices) {
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            return TacacsLog.exists(c, "tacacs_accounting") ? one(c, position, names(devices)) : null;
        } catch (SQLException e) {
            db.failed("TacacsCommands.one", e);
            return null;
        }
    }

    static Detail one(Connection c, long position, Map<Integer, String> names) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT log_position, committed_at, user_name, device_id,"
                + " virtual_server, remote_address, port, privilege_level, cmd, arguments, record, task_id, event_id,"
                + " server_id, authen_method, authen_type, authen_service, service FROM tacacs_accounting"
                + " WHERE log_position = ?")) {
            st.setQueryTimeout(5);
            st.setLong(1, position);
            try (ResultSet r = st.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                int device = r.getInt(4);
                String cmd = r.getString(9);
                String record = r.getString(11);
                boolean line = cmd != null && !cmd.isEmpty();
                String task = r.getString(12) == null ? "" : r.getString(12);
                Row row = new Row(r.getLong(1), r.getTimestamp(2).toInstant(), r.getString(3),
                        names.getOrDefault(device, "#" + device), r.getString(5), from(r.getString(6), r.getString(7)),
                        r.getInt(8), line ? TacacsLog.commandLine(cmd, r.getArray(10)) : withoutCommand(record), line,
                        record, task);
                List<Argument> arguments = new ArrayList<>();
                java.sql.Array array = r.getArray(10);
                if (array != null) {
                    for (Object o : (Object[]) array.getArray()) {
                        String a = String.valueOf(o);
                        int eq = a.indexOf('=');
                        int star = a.indexOf('*');
                        int at = eq < 0 ? star : star < 0 ? eq : Math.min(eq, star);
                        arguments.add(at < 0 ? new Argument(a, false, "")
                                : new Argument(a.substring(0, at), a.charAt(at) == '*', a.substring(at + 1)));
                    }
                }
                return new Detail(row, r.getString(13), r.getInt(14), method(r.getInt(15)), type(r.getInt(16)),
                        service(r.getInt(17)), r.getString(18), List.copyOf(arguments),
                        task.isEmpty() ? List.of() : task(c, device, task, position, names));
            }
        }
    }

    /** The task's other records on that device, in order: at most 20. */
    static List<TaskRecord> task(Connection c, int device, String task, long except, Map<Integer, String> names)
            throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT log_position, committed_at, record, cmd, arguments"
                + " FROM tacacs_accounting WHERE device_id = ? AND task_id = ? AND log_position <> ?"
                + " ORDER BY log_position LIMIT 20")) {
            st.setQueryTimeout(5);
            st.setInt(1, device);
            st.setString(2, task);
            st.setLong(3, except);
            List<TaskRecord> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    String cmd = r.getString(4);
                    String record = r.getString(3);
                    out.add(new TaskRecord(r.getLong(1), r.getTimestamp(2).toInstant(), record,
                            cmd != null && !cmd.isEmpty() ? TacacsLog.commandLine(cmd, r.getArray(5))
                                    : withoutCommand(record)));
                }
            }
            return out;
        }
    }

    /** {@code authen_method} in words (RFC 8907 §5.2). */
    static String method(int v) {
        return switch (v) {
            case 0 -> "not set";
            case 1 -> "none";
            case 2 -> "Kerberos 5";
            case 3 -> "line password";
            case 4 -> "enable password";
            case 5 -> "local";
            case 6 -> "TACACS+";
            case 8 -> "guest";
            case 0x10 -> "RADIUS";
            case 0x11 -> "Kerberos 4";
            case 0x20 -> "rcmd";
            default -> "method " + v;
        };
    }

    /** {@code authen_type} in words. */
    static String type(int v) {
        return switch (v) {
            case 0 -> "not set";
            case 1 -> "ASCII";
            case 2 -> "PAP";
            case 3 -> "CHAP";
            case 5 -> "MS-CHAP";
            case 6 -> "MS-CHAPv2";
            default -> "type " + v;
        };
    }

    /** {@code authen_service} in words. */
    static String service(int v) {
        return switch (v) {
            case 0 -> "none";
            case 1 -> "login";
            case 2 -> "enable";
            case 3 -> "PPP";
            case 5 -> "PT";
            case 6 -> "rcmd";
            case 7 -> "X.25";
            case 8 -> "NASI";
            case 9 -> "firewall proxy";
            default -> "service " + v;
        };
    }

    /** A page: its rows, whether older ones follow; {@code off} without a database, {@code problem} when unreadable. */
    /** {@code total}: how many rows the filters choose over the whole time, not only this page; -1 when not counted. */
    public record Page(List<Row> rows, boolean more, boolean off, String problem, long total) {

        public Page(List<Row> rows, boolean more, boolean off, String problem) {
            this(rows, more, off, problem, -1);
        }
    }

    /** How many rows {@code f} chooses, every page together. */
    static long count(Connection c, Filter f, ZoneId zone) throws SQLException {
        List<Object> args = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement("SELECT count(*) FROM tacacs_accounting"
                + where(f, zone, Instant.now(), args, false))) {
            st.setQueryTimeout(10);
            for (int i = 0; i < args.size(); i++) {
                st.setObject(i + 1, args.get(i));
            }
            try (ResultSet r = st.executeQuery()) {
                return r.next() ? r.getLong(1) : -1;
            }
        }
    }

    /** The page {@code f} asks for, device ids named by {@code devices} (the TACACS+ NAS entries' names). */
    public Page read(Filter f, ZoneId zone, Collection<String> devices) {
        return read(f, zone, devices, PAGE);
    }

    Page read(Filter f, ZoneId zone, Collection<String> devices, int limit) {
        if (!db.available()) {
            return new Page(List.of(), false, true, null);
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "tacacs_accounting")) {
                return new Page(List.of(), false, false, "No TACACS+ accounting yet: the PostgreSQL sink creates"
                        + " tacacs_accounting when a cluster with TACACS+ first exports.");
            }
            List<Row> rows = rows(c, f, zone, names(devices), limit + 1);
            boolean more = rows.size() > limit;
            return new Page(more ? List.copyOf(rows.subList(0, limit)) : rows, more, false, null,
                    !more && f.before() == null ? rows.size() : limit == PAGE ? count(c, f, zone) : -1);
        } catch (SQLException e) {
            db.failed("TacacsCommands.read", e);
            return new Page(List.of(), false, false, TacacsLog.problem(e));
        }
    }

    static Map<Integer, String> names(Collection<String> devices) {
        Map<Integer, String> names = new HashMap<>();
        devices.forEach(n -> names.put(TacacsLog.fnv1a(n), n));
        return names;
    }

    /** The filters as a WHERE clause, its values in {@code args}; {@code paged}: below {@code before} too. */
    static String where(Filter f, ZoneId zone, Instant now, List<Object> args, boolean paged) {
        StringBuilder w = new StringBuilder(" WHERE committed_at >= ? AND committed_at < ?");
        args.add(Timestamp.from(f.since(now, zone)));
        args.add(Timestamp.from(f.until(now)));
        if (!f.vs().isEmpty()) {
            w.append(" AND virtual_server = ?");
            args.add(f.vs());
        }
        if (!f.device().isEmpty()) {
            w.append(" AND device_id = ?");
            args.add(TacacsLog.fnv1a(f.device()));
        }
        if (f.record().isEmpty()) { // one row per command: its stop, or its start while it still runs
            w.append(" AND (task_id IS NULL OR task_id = '' OR record = 'stop' OR (record = 'start' AND NOT EXISTS"
                    + " (SELECT 1 FROM tacacs_accounting s WHERE s.device_id = tacacs_accounting.device_id"
                    + " AND s.task_id = tacacs_accounting.task_id AND s.record = 'stop')))");
        } else if (!f.record().equals("all")) {
            w.append(" AND record = ?");
            args.add(f.record());
        }
        if (!f.q().isEmpty()) {
            w.append(" AND (user_name ILIKE ? OR cmd ILIKE ? OR array_to_string(arguments, ' ') ILIKE ?"
                    + " OR remote_address ILIKE ?)");
            String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            for (int i = 0; i < 4; i++) {
                args.add(like);
            }
        }
        if (f.changesOnly()) { // every command but the known read-only ones
            w.append(" AND cmd IS NOT NULL AND cmd <> '' AND lower(cmd) <> ALL (?)");
            args.add(READ_ONLY.toArray(String[]::new));
        }
        if (paged && f.before() != null) {
            w.append(" AND log_position < ?");
            args.add(f.before());
        }
        return w.toString();
    }

    static List<Row> rows(Connection c, Filter f, ZoneId zone, Map<Integer, String> names, int limit)
            throws SQLException {
        Instant now = Instant.now();
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT log_position, committed_at, user_name, device_id, virtual_server,"
                + " remote_address, port, privilege_level, cmd, arguments, record, task_id FROM tacacs_accounting"
                + where(f, zone, now, args, true));
        sql.append(" ORDER BY log_position DESC LIMIT ?");
        args.add(limit);
        List<Row> out = new ArrayList<>();
        try (PreparedStatement st = c.prepareStatement(sql.toString())) {
            st.setQueryTimeout(10);
            for (int i = 0; i < args.size(); i++) {
                st.setObject(i + 1, args.get(i));
            }
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    int device = r.getInt(4);
                    String cmd = r.getString(9);
                    String record = r.getString(11);
                    boolean line = cmd != null && !cmd.isEmpty();
                    String task = r.getString(12);
                    out.add(new Row(r.getLong(1), r.getTimestamp(2).toInstant(), r.getString(3),
                            names.getOrDefault(device, "#" + device), r.getString(5),
                            from(r.getString(6), r.getString(7)), r.getInt(8),
                            line ? TacacsLog.commandLine(cmd, r.getArray(10)) : withoutCommand(record), line, record,
                            task == null ? "" : task, elapsed(r.getArray(10))));
                }
            }
        }
        return out;
    }

    /** The {@code elapsed_time} argument in seconds; {@code null} without one. */
    static Long elapsed(java.sql.Array arguments) throws SQLException {
        if (arguments == null) {
            return null;
        }
        for (Object o : (Object[]) arguments.getArray()) {
            String a = String.valueOf(o);
            if (a.startsWith("elapsed_time=") || a.startsWith("elapsed_time*")) {
                try {
                    return Long.parseLong(a.substring("elapsed_time=".length()).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    /** A record without a command: a shell's start or end, or a watchdog saying it is still open. */
    static String withoutCommand(String record) {
        return switch (record) {
            case "start" -> "shell started";
            case "stop" -> "shell ended";
            case "watchdog" -> "still open";
            default -> record;
        };
    }

    static String from(String address, String port) {
        String a = address == null ? "" : address;
        return port == null || port.isEmpty() ? a : a.isEmpty() ? port : a + " · " + port;
    }

    /** {@code rows} as CSV (RFC 4180), a header first; times in UTC. */
    static String csv(List<Row> rows) {
        StringBuilder out = new StringBuilder(
                "committed,user,device,virtual_server,from,privilege,command,record,task\r\n");
        for (Row r : rows) {
            out.append(r.at()).append(',')
                    .append(cell(r.user())).append(',')
                    .append(cell(r.device())).append(',')
                    .append(cell(r.virtualServer())).append(',')
                    .append(cell(r.from())).append(',')
                    .append(r.privilege()).append(',')
                    .append(cell(r.commandLine() ? r.command() : "")).append(',')
                    .append(cell(r.record())).append(',')
                    .append(cell(r.task())).append("\r\n");
        }
        return out.toString();
    }

    /** One CSV field: quoted when it holds a comma, quote or line break; a leading =, +, - or @ kept as text. */
    static String cell(String s) {
        if (s == null) {
            return "";
        }
        String v = !s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
        return v.matches("(?s).*[,\"\r\n].*") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }
}
