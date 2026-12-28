/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import io.radiusward.console.accounting.AccountingDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The job's runs over a database: a few months at a time, and quietly later when there is nothing to read. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class UsageMonthsRunTest {

    private static final String SCHEMA = "usage_run_test";

    private static UsageMonthsJob job(PGSimpleDataSource db, boolean available, UsageMonths months) {
        UsageMonthsJob job = new UsageMonthsJob();
        job.months = months;
        job.db = new AccountingDatabase() {
            @Override
            public boolean available() {
                return available;
            }

            @Override
            public Connection connection() throws SQLException {
                return db.getConnection();
            }
        };
        return job;
    }

    @Test
    void aLongHistoryFillsThreeMonthsARun() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty(SCHEMA);
        try {
            MemoryUsageMonths months = new MemoryUsageMonths();
            Instant now = Instant.parse("2026-12-20T12:00:00Z");
            assertEquals(0, job(db, false, months).runOnce(now), "no accounting database");
            assertEquals(0, job(db, true, months).runOnce(now), "no sessions table yet");
            TestDatabase.sql(db, "CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, user_name text, started_at"
                    + " timestamptz, last_received_at timestamptz NOT NULL, stopped_at timestamptz, session_seconds"
                    + " bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, virtual_server text)");
            UsageMonthsJob job = job(db, true, months);
            assertEquals(0, job.runOnce(now), "no session yet");
            TestDatabase.sql(db, "INSERT INTO accounting_session SELECT md5(g::text)::uuid, 'ann',"
                    + " timestamptz '2026-07-10 12:00Z' + g * interval '1 month', timestamptz '2026-07-10 13:00Z' + g * interval"
                    + " '1 month', timestamptz '2026-07-10 13:00Z' + g * interval '1 month', 3600, 10, 100, 'default'"
                    + " FROM generate_series(0, 4) g");
            assertEquals(3, job.runOnce(now), "July to September");
            assertEquals(2, job.runOnce(now), "October and November");
            assertEquals(0, job.runOnce(now), "December is not over");
            UsageMonths.Row ann = months.read(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 1), "", "").getFirst();
            assertEquals("ann", ann.user());
            assertEquals(5, ann.sessions());
            job.run();
            TestDatabase.sql(db, "ALTER TABLE accounting_session DROP COLUMN user_name");
            MemoryUsageMonths none = new MemoryUsageMonths();
            job(db, true, none).run(); // the query fails: logged, and tried again at the next run
            assertTrue(none.summed().isEmpty(), "a month that could not be read does not count as summed");
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }
}
