/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The TACACS+ command log and counts over the sink's and the authentication log's tables, in PostgreSQL. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class TacacsLogTest {

    @Test
    void whatRanAndWhatWasDeniedAreReadAndCountedByVirtualServer() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("tacacs_log_test");
        TestDatabase.sql(db, "CREATE TABLE tacacs_accounting (event_id uuid PRIMARY KEY, committed_at timestamptz NOT"
                + " NULL, device_id integer NOT NULL, record text NOT NULL, user_name text, port text, remote_address text,"
                + " privilege_level smallint NOT NULL, cmd text, arguments text[] NOT NULL, virtual_server text DEFAULT"
                + " 'default');"
                + " CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT NULL,"
                + " username text, calling_station_id text, reply text NOT NULL, reason text, virtual_server text NOT NULL"
                + " DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius', command text)");
        int local = TacacsLog.fnv1a("local");
        TestDatabase.sql(db, "INSERT INTO tacacs_accounting VALUES"
                + " (gen_random_uuid(), now() - interval '2 minutes', " + local + ", 'start', 'alice', 'vty0', '10.8.0.14',"
                + " 15, 'show', '{task_id=1,service=shell,cmd=show,cmd-arg=version,cmd-arg=<cr>}', 'default'),"
                + " (gen_random_uuid(), now() - interval '1 minute', " + local + ", 'stop', 'alice', 'vty0', '10.8.0.14',"
                + " 15, 'show', '{task_id=1,service=shell,cmd=show,cmd-arg=version,cmd-arg=<cr>}', 'default'),"
                + " (gen_random_uuid(), now() - interval '30 seconds', 12345, 'stop', 'bob', null, null, 1, 'reload',"
                + " '{}', 'lounge');"
                + " INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, protocol, command)"
                + " VALUES (now(), 'local', 'dave', '10.8.0.22', 'Access-Reject', 'TACACS+ authorization of configure"
                + " terminal: denied by show-only of line 14', 'tacacs', 'configure terminal'),"
                + " (now(), 'local', 'dave', '10.8.0.22', 'Access-Accept', null, 'tacacs', null),"
                + " (now(), 'local', 'eve', null, 'Access-Reject', 'wrong password', 'tacacs', null),"
                + " (now(), 'local', 'dave', null, 'Access-Accept', 'TACACS+ authorization of shell: shell by line 2',"
                + " 'tacacs', 'shell'),"
                + " (now(), 'ap-1', 'guest', null, 'Access-Reject', 'wrong password', 'radius', null)");
        try (Connection c = db.getConnection()) {
            List<TacacsLog.Command> ran = TacacsLog.ran(c, 10, null, Map.of(local, "local"));
            assertEquals(2, ran.size(), "each command's STOP, not its START");
            TacacsLog.Command show = ran.get(1);
            assertEquals("local", show.device(), "named by the id the servers make from its name");
            assertEquals("show version", show.command(), "its arguments, without <cr>");
            assertEquals("10.8.0.14 · vty0", show.from());
            assertEquals(15, show.privilege());
            assertTrue(show.ran());
            assertEquals("#12345", ran.get(0).device(), "an id it cannot name");

            List<TacacsLog.Command> denied = TacacsLog.denied(c, 10, null);
            assertEquals(1, denied.size(), "a refused command only: not logins, a shell or RADIUS");
            assertEquals("configure terminal", denied.getFirst().command());
            assertEquals("denied by show-only of line 14", denied.getFirst().reason());
            assertFalse(denied.getFirst().ran());
            assertNull(denied.getFirst().privilege());

            TacacsLog.Counts today = TacacsLog.counts(c, Instant.now().minusSeconds(3600), null, true, true);
            assertEquals(new TacacsLog.Counts(2, 1, 2, 1, null), today,
                    "logins (one rejected), commands ran and denied; an older log says nothing of codes");
            assertEquals(new TacacsLog.Counts(0, 0, 1, 0, null), TacacsLog.counts(c, Instant.now().minusSeconds(3600),
                    "lounge", true, true), "one virtual server's");
            TestDatabase.sql(db, "ALTER TABLE auth_log ADD COLUMN one_time_code boolean;"
                    + " INSERT INTO auth_log (authdate, nas, username, reply, protocol, one_time_code) VALUES"
                    + " (now(), 'local', 'm.novak', 'Access-Accept', 'tacacs', false),"
                    + " (now(), 'local', 'alice', 'Access-Accept', 'tacacs', true),"
                    + " (now(), 'ap-1', 'guest', 'Access-Accept', 'radius', false)");
            assertEquals(1L, TacacsLog.counts(c, Instant.now().minusSeconds(3600), null, true, true).withoutCode(),
                    "an admin login without a one-time code: not one with a code, an older row or a RADIUS one");
            assertEquals(1, TacacsLog.ran(c, 10, "lounge", Map.of()).size());
            assertTrue(TacacsLog.exists(c, "auth_log"));
            assertFalse(TacacsLog.exists(c, "accounting_session"));
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA tacacs_log_test CASCADE");
        }
    }

    /** Each rule's last decision, by the line the servers write into its reason, since the file in use was loaded. */
    @Test
    void eachRuleIsLastMatchedWhenItsLineLastDecided() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("tacacs_matched_test");
        try {
            TestDatabase.sql(db, "CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text"
                    + " NOT NULL, username text, reply text NOT NULL, reason text, protocol text NOT NULL DEFAULT"
                    + " 'radius', command text);"
                    + " INSERT INTO auth_log (authdate, nas, username, reply, reason, protocol, command) VALUES"
                    + " ('2026-12-20 10:00Z', 'sw', 'dave', 'Access-Accept', 'TACACS+ authorization of shell: shell by line"
                    + " 15', 'tacacs', 'shell'),"
                    + " ('2026-12-22 09:00Z', 'sw', 'dave', 'Access-Reject', 'TACACS+ authorization of configure terminal:"
                    + " denied by show-only of line 15', 'tacacs', 'configure terminal'),"
                    + " ('2026-12-21 08:00Z', 'sw', 'eve', 'Access-Reject', 'TACACS+ authorization of shell: denied by line"
                    + " 13', 'tacacs', 'shell'),"
                    + " ('2026-12-01 08:00Z', 'sw', 'eve', 'Access-Accept', 'TACACS+ authorization of shell: shell by line"
                    + " 16', 'tacacs', 'shell'),"
                    + " ('2026-12-22 11:00Z', 'ap', 'ann', 'Access-Accept', 'by line 99', 'radius', NULL)");
            try (Connection c = db.getConnection()) {
                c.createStatement().execute("SET search_path TO tacacs_matched_test");
                Map<Integer, Instant> last = TacacsLog.lastMatched(c, Instant.parse("2026-12-10T00:00:00Z"));
                assertEquals(Map.of(15, Instant.parse("2026-12-22T09:00:00Z"), 13, Instant.parse("2026-12-21T08:00:00Z")),
                        last, "line 16 decided before this file was loaded; RADIUS rows are not rules");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA IF EXISTS tacacs_matched_test CASCADE");
        }
    }
}
