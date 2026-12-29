/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What someone types or puts into an address never becomes SQL. The queries are put together from pieces, which is why
 * they carry {@code @SuppressWarnings("java:S2077")}; here each text of each filter is hostile, alone and with all the
 * others, and must reach the statement as a parameter or not at all.
 */
class SqlTextTest {

    private static final String HOSTILE = "x') OR 1=1; DROP TABLE auth_log --";
    private static final ZoneId ZONE = ZoneOffset.UTC;
    private static final Instant NOW = Instant.now();
    private static final Instant SINCE = NOW.minusSeconds(3600);
    private static final Map<Integer, String> NAS = Map.of(1, HOSTILE);

    private final List<String> statements = new ArrayList<>();
    private final List<Object> bound = new ArrayList<>();

    private interface Query<F> {
        void run(Connection c, F filter) throws Exception;
    }

    @Test
    void theLoginLogsFilters() throws Exception {
        LoginFilter plain = new LoginFilter("", "", "", "", "", "", "today", null, null, null, "", "", "", false, "", "", 0,
                "", "");
        hostile(plain, (c, f) -> {
            LoginQueries.total(c, LoginColumns.ALL, f, SINCE, NOW);
            LoginQueries.groupCount(c, LoginColumns.ALL, f, SINCE, NOW);
            LoginQueries.groups(c, LoginColumns.ALL, f, SINCE, NOW, 50);
            LoginQueries.distinct(c, LoginColumns.ALL, "reason", f, SINCE, NOW, "true");
            LoginStatistics.strip(c, LoginColumns.ALL, f, SINCE, NOW);
        });
    }

    @Test
    void theActiveSessionsFilters() throws Exception {
        hostile(new Sessions.Filter("", "", "", "", 0), (c, f) -> {
            List<Object> args = new ArrayList<>();
            Sessions.sessions(c, Sessions.where(f, ZONE, NAS, args, true), args, NAS, 50, 0, f.orderBy());
        });
    }

    @Test
    void theEndedSessionsFilters() throws Exception {
        hostile(new EndedSessions.EndedFilter("", "", "", "", "today", null, null, 0, false), (c, f) -> {
            List<Object> args = new ArrayList<>();
            EndedSessions.ended(c, EndedSessions.endedWhere(f, ZONE, NAS, args, true), args, NAS, 50, 0, true, f.orderBy());
        });
    }

    @Test
    void theAccountingRecordsFilters() throws Exception {
        hostile(new AccountingRecords.RecordFilter("", "", "", "", "today", null, null, "", null),
                (c, f) -> AccountingRecords.recordsCount(c, f, ZONE, NAS));
        hostile(new AccountingRecords.RecordFilter("", "", "", "", "today", null, null, "", null, true),
                (c, f) -> AccountingRecords.recordsCount(c, f, ZONE, NAS));
    }

    @Test
    void theUsageFilters() throws Exception {
        LocalDate day = LocalDate.now(ZONE);
        hostile(new UserUsage.UsageFilter("", "", "", "", day.minusDays(3), day),
                (c, f) -> UserUsage.usageTotals(c, f, ZONE, true));
    }

    @Test
    void theTacacsFilters() throws Exception {
        hostile(new TacacsCommands.Filter("", "", "", "", "today", null, null, null), (c, f) -> {
            List<Object> args = new ArrayList<>();
            String where = TacacsCommands.where(f, ZONE, NOW, args, true);
            SqlArgs.bind(c.prepareStatement("SELECT 1 FROM tacacs_accounting" + where), args);
        });
        TacacsLog.counts(connection(), SINCE, HOSTILE, true, true);
        TacacsLog.ran(connection(), 50, HOSTILE, NAS);
        TacacsLog.denied(connection(), 50, HOSTILE);
        assertClean("the virtual server of the TACACS+ page");
    }

    @Test
    void theTracesFilters() throws Exception {
        hostile(new TraceLog.Filter("", "", "", "", "", "", null), (c, f) -> TraceLog.read(c, f, ZONE));
    }

    /** Runs {@code query} with each text of {@code plain} hostile alone, then with all of them. */
    @SuppressWarnings("unchecked")
    private <F extends Record> void hostile(F plain, Query<F> query) throws Exception {
        RecordComponent[] parts = plain.getClass().getRecordComponents();
        var make = plain.getClass().getDeclaredConstructor(
                Arrays.stream(parts).map(RecordComponent::getType).toArray(Class[]::new));
        make.setAccessible(true);
        Object[] all = new Object[parts.length];
        for (int i = 0; i < parts.length; i++) {
            parts[i].getAccessor().setAccessible(true);
            all[i] = parts[i].getAccessor().invoke(plain);
        }
        Object[] every = all.clone();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].getType() == String.class) {
                Object[] one = all.clone();
                one[i] = HOSTILE;
                every[i] = HOSTILE;
                query.run(connection(), (F) make.newInstance(one));
                assertClean(parts[i].getName());
            }
        }
        query.run(connection(), (F) make.newInstance(every));
        assertTrue(bound.stream().anyMatch(v -> v.toString().contains("DROP TABLE")), "the text arrived as a parameter");
        assertClean("all of them");
    }

    private void assertClean(String what) {
        assertFalse(statements.isEmpty(), what + ": a statement was made");
        for (String sql : statements) {
            assertFalse(sql.contains("DROP TABLE") || sql.contains("1=1"), what + " became SQL: " + sql);
        }
        statements.clear();
        bound.clear();
    }

    /** A database that has every table and column, no matching row, and remembers what it was asked. */
    private Connection connection() {
        return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
            case "prepareStatement" -> {
                statements.add((String) a[0]);
                yield statement(p, (String) a[0]);
            }
            case "createArrayOf" -> null;
            default -> none(m.getReturnType());
        });
    }

    private PreparedStatement statement(Object connection, String sql) {
        boolean asksWhatThereIs = sql.contains("information_schema") || sql.contains("to_regclass");
        return proxy(PreparedStatement.class, (p, m, a) -> {
            if (m.getName().equals("getConnection")) {
                return connection;
            }
            if (m.getName().equals("executeQuery")) {
                int[] rows = {asksWhatThereIs ? 1 : 0};
                return proxy(ResultSet.class, (r, get, x) -> switch (get.getName()) {
                    case "next" -> rows[0]-- > 0;
                    case "getBoolean" -> true;
                    default -> none(get.getReturnType());
                });
            }
            if (m.getName().startsWith("set") && a.length == 2 && a[1] != null) {
                bound.add(a[1]);
            }
            return none(m.getReturnType());
        });
    }

    private static Object none(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        return type == int.class ? (Object) 0 : null;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler h) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, h));
    }
}
