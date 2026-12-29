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
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Every login the running and ended traces caught, from the RADIUS servers' {@code auth_trace} in PostgreSQL (ADR
 * 0052, amended), read-only: an EAP conversation's rounds as one login, found by its last round.
 */
@ApplicationScoped
@SuppressWarnings("java:S2077") // the SQL is put together from fixed text, every value is a parameter: SqlTextTest
public class TraceLog {

    static final int PAGE = 50;

    @Inject
    AccountingDatabase db;

    /** What narrows the list; {@code before}: only logins older than that one. */
    public record Filter(String q, String vs, String result, String stop, String window, String trace, Long before) {

        public Filter {
            q = q == null ? "" : q.strip();
            vs = vs == null ? "" : vs;
            result = "accepted".equals(result) || "refused".equals(result) ? result : "";
            stop = stop == null || TraceView.Stop.byStage(stop) == null ? "" : stop;
            window = "hour".equals(window) || "today".equals(window) ? window : "";
            trace = trace == null || !trace.matches("[A-Za-z0-9]{1,40}") ? "" : trace;
        }

        public boolean any() {
            return !(q + vs + result + stop + window + trace).isEmpty();
        }

        Instant from(ZoneId zone) {
            Instant now = Instant.now();
            return switch (window) {
                case "hour" -> now.minus(Duration.ofHours(1));
                case "today" -> now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
                default -> now.minus(Duration.ofDays(7));
            };
        }
    }

    /** One traced login of the list: who, where, how, and where it stopped when it was not accepted. */
    public record Row(Traces.Kept last, Traces.Login login, String why, String stopped) {

        public long id() {
            return last.id();
        }
    }

    /** The list, or why there is none: {@code off} without a database, {@code problem} when it cannot be read. */
    public record Page(List<Row> rows, boolean more, boolean off, String problem) {}

    /** The last round of each login: no later round of its conversation; a login without one is its own. */
    private static final String LAST = "(t.conversation IS NULL OR NOT EXISTS (SELECT 1 FROM auth_trace n WHERE"
            + " n.conversation = t.conversation AND (coalesce(n.round, 0), n.id) > (coalesce(t.round, 0), t.id)))";

    /** The first reason the servers gave ({@link TraceView#why}). */
    private static final String WHY = "coalesce((SELECT s->>'text' FROM jsonb_array_elements(t.steps) WITH ORDINALITY"
            + " e(s, n) WHERE s->>'stage' = 'decision' ORDER BY n LIMIT 1), (SELECT s->>'text' FROM"
            + " jsonb_array_elements(t.steps) e(s) WHERE s->>'text' ~ '^(EAP abandoned|credentials or method rejected$)'"
            + " LIMIT 1), '')";

    /** The stops a reason is tried against before {@code stop}: the first that fits is where it stopped. */
    private static String stopSql(TraceView.Stop stop) {
        StringBuilder sql = new StringBuilder();
        for (TraceView.Stop s : TraceView.Stop.values()) {
            sql.append(" AND ").append(WHY).append(s == stop ? " ~ '" : " !~ '").append(s.regex).append('\'');
            if (s == stop) {
                break;
            }
        }
        return sql.append(" AND t.decision NOT IN ('Access-Accept', 'Access-Challenge')").toString();
    }

    public Page read(Filter f, ZoneId zone) {
        if (!db.available()) {
            return new Page(List.of(), false, true, null);
        }
        try (Connection c = db.connection()) {
            return read(c, f, zone);
        } catch (SQLException e) {
            db.failed("TraceLog.read", e);
            return new Page(List.of(), false, false, "The traces can't be read now: the database does not answer in time.");
        }
    }

    static Page read(Connection c, Filter f, ZoneId zone) throws SQLException {
        if (!TacacsLog.exists(c, "auth_trace")) {
            return new Page(List.of(), false, false, null); // no trace was ever kept
        }
        if (!Traces.conversations(c) || !Traces.column(c, "protocol")) {
            return new Page(List.of(), false, false, "These RADIUS servers keep traces without their rounds: update them.");
        }
        StringBuilder where = new StringBuilder(" WHERE t.traced_at >= ? AND ").append(LAST);
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(f.from(zone)));
        if (f.before() != null) {
            where.append(" AND t.id < ?");
            args.add(f.before());
        }
        if (!f.vs().isEmpty()) {
            where.append(" AND t.virtual_server = ?");
            args.add(f.vs());
        }
        if (f.result().equals("accepted")) {
            where.append(" AND t.decision = 'Access-Accept'");
        } else if (f.result().equals("refused")) {
            where.append(" AND t.decision NOT IN ('Access-Accept', 'Access-Challenge')");
        }
        if (!f.stop().isEmpty()) {
            where.append(stopSql(TraceView.Stop.byStage(f.stop())));
        }
        if (!f.trace().isEmpty()) { // the ending of an abandoned conversation names no trace: its rounds do
            where.append(" AND (t.condition_id = ? OR EXISTS (SELECT 1 FROM auth_trace r WHERE r.conversation ="
                    + " t.conversation AND r.condition_id = ?))");
            args.add(f.trace());
            args.add(f.trace());
        }
        if (!f.q().isEmpty()) {
            String like = "%" + f.q().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (t.username ILIKE ? OR t.nas ILIKE ? OR t.calling_station_id ILIKE ?");
            args.add(like);
            args.add(like);
            args.add(like);
            String mac = f.q().toLowerCase(Locale.ROOT).replaceAll("[:.-]", "");
            if (mac.matches("[0-9a-f]{4,12}")) { // a MAC address, or part of one, in any notation
                where.append(" OR lower(regexp_replace(t.calling_station_id, '[:.-]', '', 'g')) LIKE ?");
                args.add("%" + mac + "%");
            }
            where.append(')');
        }
        List<Long> single = new ArrayList<>();
        List<String> conversations = new ArrayList<>();
        List<Long> order = new ArrayList<>();
        boolean more = false;
        try (PreparedStatement st = c.prepareStatement("SELECT t.id, t.conversation FROM auth_trace t" + where
                + " ORDER BY t.id DESC LIMIT " + (PAGE + 1))) {
            st.setQueryTimeout(5);
            for (int i = 0; i < args.size(); i++) {
                st.setObject(i + 1, args.get(i));
            }
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    if (order.size() == PAGE) {
                        more = true;
                        break;
                    }
                    order.add(r.getLong(1));
                    if (r.getString(2) == null) {
                        single.add(r.getLong(1));
                    } else {
                        conversations.add(r.getString(2));
                    }
                }
            }
        }
        List<Traces.Kept> rounds = new ArrayList<>();
        if (!single.isEmpty()) {
            rounds.addAll(Traces.read(c, " WHERE id = ANY(?)", c.createArrayOf("bigint", single.toArray()), -1));
        }
        if (!conversations.isEmpty()) {
            rounds.addAll(Traces.read(c, " WHERE conversation = ANY(?) ORDER BY round, id",
                    c.createArrayOf("text", conversations.toArray()), -1));
        }
        Map<Long, Row> rows = new HashMap<>();
        rounds.stream().collect(Collectors.groupingBy(k -> k.conversation() == null ? "#" + k.id() : k.conversation()))
                .values().forEach(g -> {
                    Traces.Kept last = g.getLast();
                    String why = TraceView.why(last);
                    TraceView.Stop stop = TraceView.Stop.of(why);
                    rows.put(last.id(), new Row(last, Traces.logins(g.reversed()).getFirst(), why,
                            stop == null ? null : new Traces.Step(stop.stage, "").stageText()));
                });
        return new Page(order.stream().map(rows::get).filter(java.util.Objects::nonNull).toList(), more, false, null);
    }

    /** How many logins each of the running traces {@code ids} caught; empty without a database. */
    public Map<String, Long> caught(Collection<String> ids) {
        if (!db.available() || ids.isEmpty()) {
            return Map.of();
        }
        try (Connection c = db.connection()) {
            return caught(c, ids);
        } catch (SQLException e) {
            db.failed("TraceLog.caught", e);
            return Map.of();
        }
    }

    static Map<String, Long> caught(Connection c, Collection<String> ids) throws SQLException {
        if (!TacacsLog.exists(c, "auth_trace") || !Traces.conversations(c)) {
            return Map.of();
        }
        try (PreparedStatement st = c.prepareStatement("SELECT condition_id, count(DISTINCT coalesce(conversation,"
                + " id::text)) FROM auth_trace WHERE traced_at >= ? AND condition_id = ANY(?) GROUP BY condition_id")) {
            st.setQueryTimeout(5);
            st.setTimestamp(1, Timestamp.from(Instant.now().minus(Duration.ofHours(25)))); // a trace runs a day at most
            st.setArray(2, c.createArrayOf("text", ids.toArray()));
            Map<String, Long> out = new HashMap<>();
            try (ResultSet r = st.executeQuery()) {
                while (r.next()) {
                    out.put(r.getString(1), r.getLong(2));
                }
            }
            return out;
        }
    }

    /** Today's logins through each NAS client, for the form to say which are busy; empty when it takes too long. */
    public Map<String, Long> loginsToday(ZoneId zone) {
        if (!db.available()) {
            return Map.of();
        }
        try (Connection c = db.connection()) {
            if (!TacacsLog.exists(c, "auth_log")) {
                return Map.of();
            }
            try (PreparedStatement st = c.prepareStatement(
                    "SELECT nas, count(*) FROM auth_log WHERE authdate >= ? GROUP BY nas")) {
                st.setQueryTimeout(2);
                st.setTimestamp(1, Timestamp.from(Instant.now().atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()));
                Map<String, Long> out = new HashMap<>();
                try (ResultSet r = st.executeQuery()) {
                    while (r.next()) {
                        out.put(r.getString(1), r.getLong(2));
                    }
                }
                return out;
            }
        } catch (SQLException e) {
            db.failed("TraceLog.loginsToday", e);
            return Map.of();
        }
    }
}
