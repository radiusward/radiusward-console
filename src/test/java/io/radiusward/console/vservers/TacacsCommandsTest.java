/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The TACACS+ command history over the sink's {@code tacacs_accounting}, in PostgreSQL. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class TacacsCommandsTest {

    private static final ZoneId UTC = ZoneId.of("UTC");

    private static TacacsCommands.Filter filter(String q, String vs, String device, String record, String window,
            Long before) {
        return new TacacsCommands.Filter(q, vs, device, record, window, null, null, before);
    }

    @Test
    void recordsAreSearchedFilteredAndPagedNewestFirst() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("tacacs_commands_test");
        int core = TacacsLog.fnv1a("core-switches");
        int access = TacacsLog.fnv1a("access-sw-3");
        try {
            TestDatabase.sql(db, "CREATE TABLE tacacs_accounting (event_id uuid PRIMARY KEY, log_position bigint NOT"
                    + " NULL, committed_at timestamptz NOT NULL, device_id integer NOT NULL, server_id integer NOT NULL,"
                    + " record text NOT NULL, flags smallint NOT NULL, user_name text, port text, remote_address text,"
                    + " privilege_level smallint NOT NULL, authen_method smallint NOT NULL, authen_type smallint NOT"
                    + " NULL, authen_service smallint NOT NULL, task_id text, service text, cmd text, arguments text[]"
                    + " NOT NULL, virtual_server text DEFAULT 'default');"
                    + " INSERT INTO tacacs_accounting VALUES"
                    + " (gen_random_uuid(), 10, now() - interval '3 days', " + core + ", 1, 'start', 0, 'm.novak', 'vty0',"
                    + " '10.8.0.14', 15, 0, 0, 0, '4466', 'shell', null, '{service=shell}', 'default'),"
                    + " (gen_random_uuid(), 11, now() - interval '3 minutes', " + core + ", 1, 'stop', 0, 'm.novak',"
                    + " 'vty0', '10.8.0.14', 15, 0, 0, 0, '4470', 'shell', 'configure', '{service=shell,cmd=configure,"
                    + "cmd-arg=terminal,cmd-arg=<cr>}', 'default'),"
                    + " (gen_random_uuid(), 12, now() - interval '2 minutes', " + access + ", 1, 'stop', 0, 'dave',"
                    + " 'vty1', '10.8.0.31', 1, 0, 0, 0, '912', 'shell', 'show', '{cmd=show,cmd-arg=interfaces,"
                    + "cmd-arg=status}', 'harbour'),"
                    + " (gen_random_uuid(), 13, now() - interval '1 minute', 999, 1, 'watchdog', 0, 'alice', null,"
                    + " null, 15, 0, 0, 0, '77', 'shell', null, '{}', 'default'),"
                    + " (gen_random_uuid(), 14, now() - interval '10 days', " + core + ", 2, 'stop', 0, 'm.novak',"
                    + " 'vty0', '10.8.0.14', 15, 6, 1, 1, '4466', 'shell', null, '{service=shell,elapsed_time=3600,"
                    + "nocmd*yes}', 'default')");
            Map<Integer, String> names = TacacsCommands.names(List.of("core-switches", "access-sw-3"));
            try (Connection c = db.getConnection()) {
                TacacsCommands.Detail d = TacacsCommands.one(c, 14, names);
                assertEquals("shell ended", d.row().command());
                assertEquals("ASCII", d.type());
                assertEquals("login", d.service());
                assertEquals("TACACS+", d.method());
                assertEquals(2, d.serverId());
                assertEquals(List.of(new TacacsCommands.Argument("service", false, "shell"),
                        new TacacsCommands.Argument("elapsed_time", false, "3600"),
                        new TacacsCommands.Argument("nocmd", true, "yes")), d.arguments(), "every argument, in order");
                assertTrue(d.argumentsText().contains("nocmd*yes\n"), "copied as sent");
                assertEquals(List.of(10L), d.task().stream().map(TacacsCommands.TaskRecord::position).toList(),
                        "its task's start, on the same device");
                assertEquals(null, TacacsCommands.one(c, 99, names), "not there");

                assertEquals(List.of(12L, 11L), TacacsCommands.rows(c, filter("", "", "", "", "today", null), UTC, names,
                        50).stream().map(TacacsCommands.Row::position).toList(), "one row per command: no watchdog");
                List<TacacsCommands.Row> month = TacacsCommands.rows(c, filter("", "", "", "", "30d", null), UTC, names, 50);
                assertEquals(List.of(14L, 12L, 11L), month.stream().map(TacacsCommands.Row::position).toList(),
                        "a finished task's start (10) left out: its stop (14) is its row");
                assertEquals(Long.valueOf(3600), month.getFirst().elapsed(), "how long it ran, from elapsed_time");
                List<TacacsCommands.Row> today = TacacsCommands.rows(c, filter("", "", "", "all", "today", null), UTC,
                        names, 50);
                assertEquals(List.of(13L, 12L, 11L), today.stream().map(TacacsCommands.Row::position).toList(),
                        "today's, newest first");
                assertEquals("#999", today.getFirst().device(), "a device no NAS entry names");
                assertEquals("still open", today.getFirst().command());
                assertEquals("show interfaces status", today.get(1).command());
                assertEquals("configure terminal", today.get(2).command(), "its <cr> left out");
                assertEquals("10.8.0.14 · vty0", today.get(2).from());

                List<TacacsCommands.Row> week = TacacsCommands.rows(c, filter("", "", "", "all", "7d", null), UTC, names, 50);
                assertEquals(4, week.size());
                assertEquals("shell started", week.getLast().command());
                assertTrue(!week.getLast().commandLine());

                assertEquals(List.of(12L), positions(c, filter("INTERFACES", "", "", "", "7d", null), names),
                        "a command's arguments, ignoring case");
                assertEquals(List.of(11L, 10L), positions(c, filter("10.8.0.14", "", "", "all", "7d", null), names),
                        "an address");
                assertEquals(List.of(12L), positions(c, filter("dav", "", "", "", "7d", null), names), "a user");
                assertEquals(List.of(), positions(c, filter("100%", "", "", "", "7d", null), names),
                        "% searched as itself");
                assertEquals(List.of(11L, 10L), positions(c, filter("", "", "core-switches", "all", "7d", null), names));
                assertEquals(List.of(12L), positions(c, filter("", "harbour", "", "", "7d", null), names));
                assertEquals(List.of(12L, 11L), positions(c, filter("", "", "", "stop", "7d", null), names));
                assertEquals(List.of(11L, 10L), positions(c, filter("", "", "", "all", "7d", 12L), names),
                        "the older ones after a page");
                assertEquals(List.of(13L, 12L), TacacsCommands.rows(c, filter("", "", "", "all", "7d", null), UTC, names, 2)
                        .stream().map(TacacsCommands.Row::position).toList(), "a page's length");

                String csv = TacacsCommands.csv(today);
                assertTrue(csv.startsWith("committed,user,device,virtual_server,from,privilege,command,record,task\r\n"),
                        csv);
                assertTrue(csv.contains(",dave,access-sw-3,harbour,10.8.0.31 · vty1,1,show interfaces status,stop,912\r\n"),
                        csv);
                assertTrue(csv.contains(",alice,#999,default,,15,,watchdog,77\r\n"), "no command for a watchdog: " + csv);
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA tacacs_commands_test CASCADE");
        }
    }

    private static List<Long> positions(Connection c, TacacsCommands.Filter f, Map<Integer, String> names)
            throws Exception {
        return TacacsCommands.rows(c, f, UTC, names, 50).stream().map(TacacsCommands.Row::position).toList();
    }
}
