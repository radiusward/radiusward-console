/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.radiusward.console.TestDatabase;
import io.radiusward.console.accounting.AccountingDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The month sums in PostgreSQL, and the job that makes them from radiusward's sessions. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcUsageMonthsTest {

    private static final LocalDate SEP = LocalDate.of(2026, 9, 1);
    private static final LocalDate OCT = LocalDate.of(2026, 10, 1);
    private static final LocalDate NOV = LocalDate.of(2026, 11, 1);
    private static final Instant NOV5 = Instant.parse("2026-11-05T12:00:00Z");

    private PGSimpleDataSource db;
    private UsageMonths months;

    @BeforeEach
    void freshSchema() throws Exception {
        db = TestDatabase.migrated("usage_test");
        months = new JdbcUsageMonths(db);
    }

    private static UsageMonths.Row row(String user, String vs, long n) {
        return new UsageMonths.Row(user, vs, n, n * 60, n * 100, n * 10);
    }

    private List<UsageMonths.Row> read(UsageMonths from, LocalDate a, LocalDate b, String vs, String name) {
        return from.read(a, b, vs, name).stream()
                .sorted(Comparator.comparing(UsageMonths.Row::user).thenComparing(UsageMonths.Row::virtualServer)).toList();
    }

    @Test
    void monthsAddUpPerUserAndVirtualServerAndAreFiltered() {
        for (UsageMonths m : List.of(months, new MemoryUsageMonths())) { // the development one answers alike
            m.store(SEP, List.of(row("ann", "default", 2), row("ann", "lab", 1), row("a_b", "default", 1)), NOV5);
            m.store(OCT, List.of(row("ann", "default", 3), row("Annika", "default", 1)), NOV5);
            assertEquals(Map.of(SEP, NOV5, OCT, NOV5), m.summed());
            assertEquals(List.of(row("Annika", "default", 1), row("a_b", "default", 1), row("ann", "default", 5),
                    row("ann", "lab", 1)), read(m, SEP, NOV, "", null), "both months");
            assertEquals(List.of(row("Annika", "default", 1), row("ann", "default", 3)), read(m, OCT, NOV, null, ""),
                    "October alone");
            assertEquals(List.of(row("ann", "lab", 1)), read(m, SEP, NOV, "lab", "AN"));
            assertEquals(List.of(row("a_b", "default", 1)), read(m, SEP, NOV, "", "_"), "an underscore is no wildcard");
            assertEquals(List.of(), read(m, SEP, NOV, "", "%"), "nor a per cent sign");
        }
    }

    @Test
    void aMonthSummedAgainTakesLateRecordsAndNeverLosesUse() throws Exception {
        for (UsageMonths m : List.of(months, new MemoryUsageMonths())) {
            m.store(OCT, List.of(row("ann", "default", 5), row("bob", "default", 2), row("cy", "default", 4)), NOV5);
            Instant later = NOV5.plusSeconds(86_400);
            // a late Stop for ann; bob's sessions deleted since, and three of cy's four
            m.store(OCT, List.of(row("ann", "default", 6), row("cy", "default", 1), row("dee", "default", 1)), later);
            assertEquals(List.of(row("ann", "default", 6), row("bob", "default", 2), row("cy", "default", 4),
                    row("dee", "default", 1)), read(m, OCT, NOV, "", ""));
            assertEquals(later, m.summed().get(OCT));
        }
        try (Connection c = db.getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT users FROM usage_month_summed")) {
            r.next();
            assertEquals(4, r.getInt(1), "the users it has, not those of the last sum");
        }
    }

    @Test
    void aMonthThatFailsHalfwayIsNotStored() {
        List<UsageMonths.Row> rows = List.of(row("ann", "default", 1), new UsageMonths.Row(null, "default", 1, 1, 1, 1));
        assertThrows(IllegalStateException.class, () -> months.store(OCT, rows, NOV5));
        assertEquals(Map.of(), months.summed());
        assertEquals(List.of(), months.read(OCT, NOV, "", ""));
    }

    /** The accounting database: the same one here. */
    private AccountingDatabase accounting(boolean available) {
        return new AccountingDatabase() {
            @Override
            public boolean available() {
                return available;
            }

            @Override
            public Connection connection() throws SQLException {
                return db.getConnection();
            }
        };
    }

    @Test
    void theJobSumsFinishedMonthsAndKeepsThemWhenTheirSessionsAreDeleted() throws Exception {
        UsageMonthsJob job = new UsageMonthsJob();
        job.months = months;
        job.db = accounting(false);
        assertEquals(0, job.runOnce(NOV5), "no accounting database");
        job.db = accounting(true);
        assertEquals(0, job.runOnce(NOV5), "no sessions table yet");

        TestDatabase.sql(db, "CREATE TABLE accounting_session (user_name text, virtual_server text, session_seconds bigint,"
                + " started_at timestamptz, stopped_at timestamptz, last_received_at timestamptz, output_octets bigint,"
                + " input_octets bigint)");
        assertEquals(0, job.runOnce(NOV5), "none in it");
        TestDatabase.sql(db, "INSERT INTO accounting_session VALUES"
                + " ('ann', NULL, 60, '2026-10-01T00:00:00Z', '2026-10-01T00:01:00Z', '2026-10-01T00:01:00Z', 100, 10),"
                // no session time: from its start to its stop
                + " ('ann', 'default', NULL, '2026-10-31T23:59:59Z', '2026-11-01T00:00:59Z', '2026-11-01T00:00:59Z', 100, 10),"
                + " ('ann', 'default', 60, '2026-11-01T00:00:00Z', NULL, '2026-11-01T00:01:00Z', 100, 10)," // November's
                + " (NULL, 'default', 60, '2026-10-02T00:00:00Z', NULL, '2026-10-02T00:01:00Z', 100, 10)");
        assertEquals(1, job.runOnce(NOV5), "October: November is not finished");
        assertEquals(List.of(row("ann", "default", 2)), months.read(OCT, NOV, "", ""));
        assertEquals(0, job.runOnce(NOV5.plusSeconds(3600)), "not twice a day");

        // radiusward deletes sessions a few days after they end: the next day's sum has one of the two
        TestDatabase.sql(db, "DELETE FROM accounting_session WHERE started_at < '2026-10-15'");
        assertEquals(1, job.runOnce(NOV5.plusSeconds(90_000)));
        assertEquals(List.of(row("ann", "default", 2)), months.read(OCT, NOV, "", ""), "her use is still whole");
    }

    @Test
    void aLongHistoryFillsAFewMonthsARun() throws Exception {
        UsageMonthsJob job = new UsageMonthsJob();
        job.months = months;
        job.db = accounting(true);
        TestDatabase.sql(db, "CREATE TABLE accounting_session (user_name text, virtual_server text, session_seconds bigint,"
                + " started_at timestamptz, stopped_at timestamptz, last_received_at timestamptz, output_octets bigint,"
                + " input_octets bigint); INSERT INTO accounting_session VALUES"
                + " ('ann', NULL, 60, '2026-06-10T00:00:00Z', NULL, '2026-06-10T00:01:00Z', 1, 1)");
        assertEquals(3, job.runOnce(NOV5));
        assertEquals(2, job.runOnce(NOV5), "June to October are five");
        assertEquals(0, job.runOnce(NOV5));
    }
}
