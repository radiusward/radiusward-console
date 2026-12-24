/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.radiusward.console.TestDatabase;
import io.radiusward.console.bulk.BulkRun;
import io.radiusward.console.bulk.JdbcBulkRuns;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** Bulk runs in the console's PostgreSQL (V12): saved, updated as they go, read back newest first. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcBulkRunsTest {

    @Test
    void aRunIsSavedUpdatedAndReadBack() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("bulk_runs_test");
        try {
            TestDatabase.sql(db, Files.readString(Path.of("src/main/resources/db/migration/V12__bulk_coa.sql")));
            JdbcBulkRuns runs = new JdbcBulkRuns(db);
            Instant t = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            BulkRun r = new BulkRun("a", "otto", "change", "Session-Timeout = 600", "NAS client hotel", "harbour", 10,
                    0, 0, 0, 0, 0, "running", t, t, null, null);
            runs.save(r);
            BulkRun later = r.counted(4, 3, 1, 0, 0, t.plusSeconds(1));
            runs.save(later);
            BulkRun ended = later.ended("stopped", t.plusSeconds(2), "the RADIUS servers refused it: x");
            runs.save(ended);
            assertEquals(ended, runs.find("a").orElseThrow(), "the last save wins, every field");
            runs.save(new BulkRun("b", "ada", "disconnect", null, "started today", null, 1, 1, 1, 0, 0, 0, "done",
                    t.plusSeconds(5), t.plusSeconds(5), t.plusSeconds(5), null));
            assertEquals(List.of("b", "a"), runs.recent(10).stream().map(BulkRun::id).toList(), "newest first");
            assertEquals(java.util.Optional.empty(), runs.find("nope"));
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA bulk_runs_test CASCADE");
        }
    }
}
