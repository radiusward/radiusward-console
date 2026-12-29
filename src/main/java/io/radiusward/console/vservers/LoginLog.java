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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Login log (the mockup logins.html): every RADIUS and TACACS+ login the RADIUS servers decided, from their
 * authentication log in PostgreSQL ({@code auth_log}, ADR 0058), read-only (notes/architecture.md 1.13). TACACS+
 * command authorizations are on the TACACS+ page, not here.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class LoginLog {

    /** At most this many rows a page. */
    static final int PAGE = 50;

    @Inject
    AccountingDatabase db;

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
    public record Page(List<Login> logins, boolean more, LoginStatistics.Counts counts, List<String> reasons,
            List<String> nasClients, boolean off, String problem, long total, LoginStatistics.Summary summary,
            Map<Long, Long> repeats, LoginStatistics.Strip strip, List<LoginQueries.Group> groups, long groupTotal) {

        public Page(List<Login> logins, boolean more, LoginStatistics.Counts counts, List<String> reasons,
                List<String> nasClients, boolean off, String problem, long total, LoginStatistics.Summary summary,
                Map<Long, Long> repeats, LoginStatistics.Strip strip, List<LoginQueries.Group> groups) {
            this(logins, more, counts, reasons, nasClients, off, problem, total, summary, repeats, strip, groups, -1);
        }

        /** Whether more groups follow this page. */
        public boolean moreGroups(int page) {
            return groupTotal > (long) (page + 1) * PAGE;
        }

        public Page(List<Login> logins, boolean more, LoginStatistics.Counts counts, List<String> reasons,
                List<String> nasClients, boolean off, String problem, long total, LoginStatistics.Summary summary,
                Map<Long, Long> repeats) {
            this(logins, more, counts, reasons, nasClients, off, problem, total, summary, repeats, null, List.of());
        }

        public Page(List<Login> logins, boolean more, LoginStatistics.Counts counts, List<String> reasons,
                List<String> nasClients, boolean off, String problem) {
            this(logins, more, counts, reasons, nasClients, off, problem, -1, null, Map.of());
        }

        public Page(List<Login> logins, boolean more, LoginStatistics.Counts counts, List<String> reasons,
                List<String> nasClients, boolean off, String problem, long total) {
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

    public Page read(LoginFilter f, ZoneId zone) {
        if (!db.available()) {
            return new Page(List.of(), false, null, List.of(), List.of(), true, null);
        }
        Instant now = Instant.now();
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return new Page(List.of(), false, null, List.of(), List.of(), false, NO_TABLE);
            }
            LoginColumns cols = LoginColumns.of(c);
            Instant since = f.since(now, zone);
            Instant until = f.until(now);
            List<Login> rows = LoginQueries.logins(c, cols, f, since, until, PAGE + 1);
            boolean more = rows.size() > PAGE;
            rows = more ? rows.subList(0, PAGE) : rows;
            LoginStatistics.Counts counts = LoginStatistics.counts(c, cols, f, since, until);
            // the status line's exact counts where they count the same rows; a narrower filter counted, up to a cap
            boolean any = f.reason().isEmpty() && f.why().isEmpty();
            long total = !any ? LoginQueries.total(c, cols, f, since, until)
                    : f.result().isEmpty() ? counts.logins()
                    : f.result().equals("rejected") ? counts.rejected()
                    : f.result().equals("accepted") ? counts.logins() - counts.rejected()
                    : LoginQueries.total(c, cols, f, since, until);
            return new Page(rows, more, counts,
                    LoginQueries.distinct(c, cols, "reason", f, since, until, "reply = 'Access-Reject'"),
                    LoginQueries.distinct(c, cols, "nas", f, since, until, "true"), false, null, total,
                    LoginStatistics.summary(c, cols, f, since, until), LoginQueries.repeats(c, rows),
                            LoginStatistics.strip(c, cols, f, since, until),
                    f.group() ? LoginQueries.groups(c, cols, f, since, until, PAGE) : List.of(),
                    f.group() ? LoginQueries.groupCount(c, cols, f, since, until) : -1);
        } catch (SQLException e) {
            db.failed("LoginLog.read", e);
            return new Page(List.of(), false, null, List.of(), List.of(), false, TacacsLog.problem(e));
        }
    }

    /** The rows to export: the filter's, newest first, up to {@code limit}; empty when they cannot be read. */
    public Export export(LoginFilter f, ZoneId zone, int limit) {
        if (!db.available()) {
            return new Export(List.of(), true, null);
        }
        Instant now = Instant.now();
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return new Export(List.of(), false, NO_TABLE);
            }
            return new Export(LoginQueries.logins(c, LoginColumns.of(c), f, f.since(now, zone), f.until(now), limit),
                    false, null);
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

    /** One login, and what came before it; {@code null} when there is none such. */
    public Login one(long id) {
        if (!db.available()) {
            return null;
        }
        try (Connection c = db.connection()) {
            try (PreparedStatement st = c.prepareStatement(LoginColumns.of(c).select() + " WHERE id = ?")) {
                st.setQueryTimeout(5);
                st.setLong(1, id);
                try (ResultSet r = st.executeQuery()) {
                    return r.next() ? LoginQueries.login(r) : null;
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
                        + " FROM auth_log WHERE username = ? AND " + LoginColumns.of(c).logins() + " AND authdate < ?")) {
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
}
