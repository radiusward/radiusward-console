/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Overview's two login tables over a window: by kind and by reason of the rejects. The kinds are the Login log's
 * filters, so a row's count is the count its link shows; a device that logs in with its MAC is also Wi-Fi or wired.
 */
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
record LoginBreakdown(LoginStatistics.Counts counts, List<Kind> kinds, List<Reason> reasons, long otherReasons,
        LoginStatistics.Strip strip, Map<String, OfServer> servers) {

    static final LoginBreakdown NONE = new LoginBreakdown(new LoginStatistics.Counts(0, 0, 0, "", 0), List.of(),
            List.of(), 0, new LoginStatistics.Strip(List.of(), 0), Map.of());

    /** Shown by name; the rest is "other reasons". */
    static final int REASONS = 6;

    /** The rejected share of a kind worth a look, of at least this many logins. */
    private static final int ENOUGH = 10;

    private static final String[][] KINDS = {{"wifi", "Wi‑Fi"}, {"wired", "Wired"}, {"virtual", "VPN and PPP"},
            {"mac", "Devices (MAC)"}, {"tacacs", "Network admin (TACACS+)"}};

    /** One kind; {@code id} is its Login log filter, empty for the logins that say no kind. */
    public record Kind(String id, String name, long logins, long rejected, long most) {

        public String rejectedText() {
            return String.format(Locale.ROOT, "%.1f %%", 100.0 * rejected / logins);
        }

        public boolean high() {
            return LoginBreakdown.high(logins, rejected);
        }

        /** Its bar, in tenths of the widest one. */
        public long tenths() {
            return Math.max(1, Math.round(10.0 * logins / most)) * 10;
        }
    }

    /** A virtual server's logins of the window. */
    public record OfServer(long logins, long rejected) {

        static final OfServer NONE = new OfServer(0, 0);

        public String rejectedText() {
            return logins == 0 ? "" : Math.round(100.0 * rejected / logins) + " %";
        }

        public boolean high() {
            return LoginBreakdown.high(logins, rejected);
        }
    }

    /** A reject rate worth a look: a quarter or more, of enough logins to mean something. */
    static boolean high(long logins, long rejected) {
        return logins >= ENOUGH && rejected * 4 >= logins;
    }

    public record Reason(String text, long rejects) {}

    static LoginBreakdown read(Connection c, LoginFilter f, Instant since, Instant until) throws SQLException {
        LoginColumns cols = LoginColumns.of(c);
        LoginStatistics.Counts counts = LoginStatistics.counts(c, cols, f, since, until);
        List<Reason> reasons = reasons(c, cols, f, since, until);
        long named = reasons.stream().mapToLong(Reason::rejects).sum();
        return new LoginBreakdown(counts, kinds(c, cols, f, since, until), reasons,
                Math.max(0, counts.rejected() - named), LoginStatistics.strip(c, cols, f, since, until),
                servers(c, cols, f, since, until));
    }

    private static Map<String, OfServer> servers(Connection c, LoginColumns cols, LoginFilter f, Instant since,
            Instant until) throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT virtual_server, count(*), count(*) FILTER (WHERE reply ="
                + " 'Access-Reject') FROM auth_log" + where + " GROUP BY virtual_server")) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            Map<String, OfServer> out = new HashMap<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(r.getString(1) == null ? "default" : r.getString(1), new OfServer(r.getLong(2), r.getLong(3)));
                }
            }
            return Map.copyOf(out);
        }
    }

    private static List<Kind> kinds(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until)
            throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT count(*), count(*) FILTER (WHERE reply = 'Access-Reject')");
        List<Object> args = new ArrayList<>();
        for (String[] k : KINDS) {
            for (String reply : new String[] {"", " AND reply = 'Access-Reject'"}) {
                sql.append(", count(*) FILTER (WHERE true");
                LoginWhere.whereKind(sql, cols, k[0], args);
                sql.append(reply).append(')');
            }
        }
        sql.append(" FROM auth_log").append(LoginWhere.where(cols, f, since, until, args));
        try (PreparedStatement st = c.prepareStatement(sql.toString())) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            try (ResultSet r = st.executeQuery()) {
                r.next();
                List<String[]> names = new ArrayList<>();
                List<long[]> found = new ArrayList<>();
                long rest = r.getLong(1);
                long restRejected = r.getLong(2);
                for (int i = 0; i < KINDS.length; i++) {
                    long n = r.getLong(3 + 2 * i);
                    long rejected = r.getLong(4 + 2 * i);
                    names.add(KINDS[i]);
                    found.add(new long[] {n, rejected});
                    if (!KINDS[i][0].equals("mac")) { // counted among Wi-Fi or wired as well
                        rest -= n;
                        restRejected -= rejected;
                    }
                }
                names.add(new String[] {"", "Not said by the device"});
                found.add(new long[] {rest, restRejected});
                long most = found.stream().mapToLong(x -> x[0]).max().orElse(0);
                List<Kind> out = new ArrayList<>();
                for (int i = 0; i < found.size(); i++) {
                    if (found.get(i)[0] > 0) {
                        out.add(new Kind(names.get(i)[0], names.get(i)[1], found.get(i)[0], found.get(i)[1], most));
                    }
                }
                return List.copyOf(out);
            }
        }
    }

    private static List<Reason> reasons(Connection c, LoginColumns cols, LoginFilter f, Instant since, Instant until)
            throws SQLException {
        List<Object> args = new ArrayList<>();
        String where = LoginWhere.where(cols, f, since, until, args);
        try (PreparedStatement st = c.prepareStatement("SELECT reason, count(*) FROM auth_log" + where
                + " AND reply = 'Access-Reject' AND reason IS NOT NULL GROUP BY reason ORDER BY count(*) DESC, reason"
                + " LIMIT " + REASONS)) {
            st.setQueryTimeout(10);
            LoginWhere.bind(st, args);
            List<Reason> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new Reason(r.getString(1), r.getLong(2)));
                }
            }
            return List.copyOf(out);
        }
    }

    /** The NAS clients whose sessions ended without a Stop since {@code since}, by their id in the records. */
    static List<long[]> lostStops(Connection c, Instant since) throws SQLException {
        try (PreparedStatement st = c.prepareStatement("SELECT nas_id, count(*), count(*) FILTER (WHERE close_cause = "
                + VirtualServerAccounting.IDLE_TIMEOUT + ") FROM accounting_session WHERE stopped_at >= ?"
                + " GROUP BY nas_id ORDER BY 3 DESC, 1 LIMIT 20")) {
            st.setQueryTimeout(10);
            st.setTimestamp(1, Timestamp.from(since));
            List<long[]> out = new ArrayList<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.add(new long[] {r.getInt(1), r.getLong(2), r.getLong(3)});
                }
            }
            return out;
        }
    }
}
