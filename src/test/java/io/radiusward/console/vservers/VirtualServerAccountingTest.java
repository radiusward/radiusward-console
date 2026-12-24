/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** A virtual server's Accounting tab over the sink's {@code accounting_session}: its sessions, today's by how they ended. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class VirtualServerAccountingTest {

    @Test
    void itsOwnSessionsAreCountedAndTodaysEndedOnesByHowTheyEnded() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("vs_accounting_test");
        try {
            TestDatabase.sql(db, "CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, last_received_at"
                    + " timestamptz NOT NULL, stopped_at timestamptz, close_cause smallint NOT NULL DEFAULT 0,"
                    + " virtual_server text DEFAULT 'default');"
                    + " INSERT INTO accounting_session (session_key, last_received_at, stopped_at, close_cause,"
                    + " virtual_server) VALUES"
                    + " (gen_random_uuid(), now() - interval '2 seconds', null, 0, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '1 minute', null, 0, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '5 minutes', now() - interval '5 minutes', 0, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '6 minutes', now() - interval '6 minutes', 0, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '7 minutes', now() - interval '7 minutes', 3, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '8 minutes', now() - interval '8 minutes', 2, 'harbour'),"
                    + " (gen_random_uuid(), now() - interval '3 days', now() - interval '3 days', 0, 'harbour'),"
                    + " (gen_random_uuid(), now(), null, 0, 'default')");
            Instant midnight = Instant.now().minusSeconds(3600); // "today" starts an hour ago here
            try (Connection c = db.getConnection()) {
                VirtualServerAccounting.Facts f = VirtualServerAccounting.sessions(c, "harbour", midnight);
                assertEquals(2, f.active(), "its open sessions, not default's");
                assertEquals(4, f.endedToday(), "not the one of three days ago");
                assertEquals(2, f.byStop());
                assertEquals(1, f.byIdle());
                assertEquals(1, f.byRestart());
                assertEquals("50", f.stopShare());
                assertEquals("25", f.idleShare());
                assertTrue(f.newestText().endsWith("s ago"), f.newestText());
                VirtualServerAccounting.Facts none = VirtualServerAccounting.sessions(c, "pier", midnight);
                assertNull(none.newest(), "no record yet");
                assertEquals("0", none.stopShare(), "nothing ended: no division by zero");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA vs_accounting_test CASCADE");
        }
    }

    @Test
    void whatThePostgresSinkKeepsIsReadFromItsOwnTable() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("sink_settings_test");
        try {
            TestDatabase.sql(db, "CREATE TABLE sink_settings (sink text PRIMARY KEY, mode text NOT NULL,"
                    + " events_retention_seconds bigint NOT NULL, sessions_retention_seconds bigint NOT NULL,"
                    + " tacacs_retention_seconds bigint NOT NULL, updated_at timestamptz NOT NULL DEFAULT now());"
                    + " INSERT INTO sink_settings VALUES ('pg', 'sessions+events', 7776000, 0, 2592000, now())");
            try (java.sql.Connection c = db.getConnection()) {
                java.util.List<SinkHealth.Kept> kept = SinkHealth.kept(c);
                assertEquals(1, kept.size());
                assertEquals("90 days", kept.getFirst().eventsText());
                assertEquals("for good", kept.getFirst().sessionsText());
                assertEquals("30 days", kept.getFirst().tacacsText());
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA sink_settings_test CASCADE");
        }
    }
}
