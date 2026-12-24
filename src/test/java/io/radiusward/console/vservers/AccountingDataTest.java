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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** Accounting's tabs over the sink's tables: records, ended sessions and usage, in PostgreSQL. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class AccountingDataTest {

    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final String S1 = "00000000-0000-0000-0000-000000000001";

    @Test
    void recordsEndedSessionsAndUsageAreReadFilteredAndSummed() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("accounting_data_test");
        int hall = TacacsLog.fnv1a("ap-hall-03");
        int bras = 7; // an entry with its own id
        Map<Integer, String> names = Map.of(hall, "ap-hall-03", bras, "bras-east-1");
        try {
            TestDatabase.sql(db, "CREATE TABLE accounting_event (commit_day date NOT NULL, event_id uuid NOT NULL,"
                    + " log_position bigint NOT NULL, received_at timestamptz NOT NULL, nas_id integer NOT NULL,"
                    + " session_key uuid, status_type smallint NOT NULL, session_seconds bigint, input_octets bigint NOT"
                    + " NULL, output_octets bigint NOT NULL, user_name text, terminate_cause integer, nas_device text,"
                    + " virtual_server text DEFAULT 'default', calling_station_id text, framed_ip inet,"
                    + " source_event_at timestamptz, PRIMARY KEY (commit_day, event_id));"
                    + " INSERT INTO accounting_event VALUES"
                    + " (current_date, gen_random_uuid(), 1, now() - interval '20 minutes', " + hall + ", '" + S1
                    + "', 1, null, 0, 0, 'b.nowak', null, null, 'default'),"
                    + " (current_date, gen_random_uuid(), 2, now() - interval '10 minutes', " + hall + ", '" + S1
                    + "', 3, 600, 100, 2000, 'b.nowak', null, null, 'default'),"
                    + " (current_date, gen_random_uuid(), 3, now() - interval '5 minutes', " + hall + ", '" + S1
                    + "', 2, 900, 200, 3000, 'b.nowak', 1, null, 'default'),"
                    + " (current_date, gen_random_uuid(), 4, now() - interval '30 seconds', " + bras + ", null, 7, null,"
                    + " 0, 0, null, null, null, 'default'),"
                    + " (current_date, gen_random_uuid(), 5, now() - interval '20 seconds', " + hall + ", null, 3, 60,"
                    + " 1, 2, 'p.lee', null, null, 'harbour');"
                    + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                    + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, started_at"
                    + " timestamptz, last_received_at timestamptz NOT NULL, stopped_at timestamptz, session_seconds"
                    + " bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, close_cause smallint NOT"
                    + " NULL DEFAULT 0, terminate_cause integer, nas_device text, virtual_server text DEFAULT"
                    + " 'default');"
                    + " INSERT INTO accounting_session VALUES"
                    + " ('" + S1 + "', " + hall + ", 'A1', 'b.nowak', '84-63-B0-E4-B2-BA', '10.21.14.204',"
                    + " now() - interval '20 minutes', now() - interval '5 minutes', now() - interval '5 minutes', 900,"
                    + " 200, 3000, 0, 1, null, 'default'),"
                    + " (gen_random_uuid(), " + bras + ", 'B1', 'f.rossi', null, null, now() - interval '40 minutes',"
                    + " now() - interval '1 minute', now() - interval '1 minute', null, 10, 20, 2, null, null, 'default'),"
                    + " (gen_random_uuid(), " + bras + ", 'B2', 'guest-1', null, null, now() - interval '50 minutes',"
                    + " now() - interval '30 minutes', now() - interval '2 minutes', 1200, 5, 5, 3, null, null,"
                    + " 'default'),"
                    + " (gen_random_uuid(), " + hall + ", 'B3', 'b.nowak', null, null, now() - interval '3 minutes',"
                    + " now(), null, 120, 1000, 9000, 0, null, null, 'default'),"
                    + " (gen_random_uuid(), " + hall + ", 'C1', 'b.nowak', null, null, now() - interval '30 minutes',"
                    + " now(), now(), 60, 1, 1, 0, null, null, 'harbour'),"
                    + " (gen_random_uuid(), " + hall + ", 'OLD', 'b.nowak', null, null, now() - interval '70 days',"
                    + " now() - interval '70 days', now() - interval '70 days', 60, 1, 1, 0, null, null, 'default')");
            try (Connection c = db.getConnection()) {
                List<AccountingData.Record> all = AccountingData.records(c,
                        new AccountingData.RecordFilter("", "", "", "15m", "", null), UTC, names, 50);
                assertEquals(List.of(5L, 4L, 3L, 2L), all.stream().map(AccountingData.Record::position).toList(),
                        "the last 15 minutes, newest first");
                assertEquals("bras-east-1", all.get(1).nas(), "an entry with its own id");
                assertEquals("Accounting-On", all.get(1).typeText());
                assertEquals("User-Request", all.get(2).causeText());
                assertEquals("15 m", all.get(2).timeText());
                assertEquals(List.of(3L), positions(c, new AccountingData.RecordFilter("stop", "", "", "today", "",
                        null), names));
                assertEquals(List.of(4L), positions(c, new AccountingData.RecordFilter("on-off", "", "", "today", "",
                        null), names));
                assertEquals(List.of(5L), positions(c, new AccountingData.RecordFilter("", "", "harbour", "today", "",
                        null), names));
                assertEquals(List.of(4L), positions(c, new AccountingData.RecordFilter("", "bras-east-1", "", "today",
                        "", null), names));
                assertEquals(List.of(3L, 2L, 1L), positions(c, new AccountingData.RecordFilter("", "", "", "15m", S1,
                        null), names), "one session's records, however old");
                assertEquals(List.of(2L, 1L), positions(c, new AccountingData.RecordFilter("", "", "", "today", "",
                        3L), names), "older than a page");

                AccountingData.Cards cards = AccountingData.cards(c, "", UTC, names);
                assertEquals(4, cards.endedToday(), "ended today: not the open one or the one 70 days ago");
                assertEquals(1, cards.byRestart());
                assertEquals(1, cards.byIdle());
                assertEquals(2, cards.byStop());
                assertEquals("bras-east-1", cards.idleTopNas());
                assertEquals("100", cards.idleTopShare());
                assertEquals(2 / 60.0, cards.perSecond(), 1e-9, "two records in the last minute");
                assertEquals(1, AccountingData.cards(c, "harbour", UTC, names).endedToday(), "one virtual server's");

                assertEquals(List.of("B1", "B2", "A1"), ended(c, new AccountingData.EndedFilter("", "", "", "default",
                        "today", 0), names), "default's ended today, newest first");
                assertEquals(List.of("B2"), ended(c, new AccountingData.EndedFilter("", "idle", "", "", "today", 0),
                        names));
                assertEquals(List.of("B1"), ended(c, new AccountingData.EndedFilter("", "restart", "", "", "today", 0),
                        names));
                assertEquals(List.of("C1", "A1"), ended(c, new AccountingData.EndedFilter("", "stop", "", "", "today",
                        0), names));
                assertEquals(List.of("A1"), ended(c, new AccountingData.EndedFilter("84:63:b0", "", "", "", "today",
                        0), names), "a MAC however it is written");
                List<Object> args = new ArrayList<>();
                AccountingData.Ended a1 = AccountingData.ended(c, AccountingData.endedWhere(new AccountingData
                        .EndedFilter("A1", "", "", "", "today", 0), UTC, names, args), args, names, 5, 0).getFirst();
                assertEquals("Stop", a1.howText());
                assertEquals("User-Request", a1.howDetail());
                assertTrue(AccountingData.endedCsv(List.of(a1)).contains(",Stop (User-Request)\r\n"));

                List<AccountingData.Usage> usage = AccountingData.usage(c, new AccountingData.UsageFilter("", "", ""),
                        UTC, 50);
                AccountingData.Usage bob = usage.stream().filter(u -> u.user().equals("b.nowak")
                        && u.virtualServer().equals("default")).findFirst().orElseThrow();
                assertEquals(2, bob.sessions(), "this month's: the ended one and the open one, not 70 days ago");
                assertEquals(1020, bob.seconds());
                assertEquals(12000, bob.down(), "output octets: to the user");
                assertEquals(1200, bob.up());
                assertEquals("b.nowak", usage.getFirst().user(), "most data first");
                assertTrue(usage.stream().anyMatch(u -> u.user().equals("b.nowak") && u.virtualServer().equals(
                        "harbour")), "the same name on another virtual server: another row");
                assertEquals(1, AccountingData.usage(c, new AccountingData.UsageFilter("", "harbour", ""), UTC, 50)
                        .size());
                String anonymous = AccountingData.usageCsv(usage, true);
                assertTrue(!anonymous.contains("b.nowak") && anonymous.contains(AccountingData.anonymous("b.nowak")),
                        anonymous);
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA accounting_data_test CASCADE");
        }
    }

    private static List<Long> positions(Connection c, AccountingData.RecordFilter f, Map<Integer, String> names)
            throws Exception {
        return AccountingData.records(c, f, UTC, names, 50).stream().map(AccountingData.Record::position).toList();
    }

    private static List<String> ended(Connection c, AccountingData.EndedFilter f, Map<Integer, String> names)
            throws Exception {
        List<Object> args = new ArrayList<>();
        String where = AccountingData.endedWhere(f, UTC, names, args);
        List<String> ids = new ArrayList<>();
        try (var st = c.prepareStatement("SELECT acct_session_id FROM accounting_session" + where
                + " ORDER BY stopped_at DESC")) {
            for (int i = 0; i < args.size(); i++) {
                st.setObject(i + 1, args.get(i));
            }
            try (var r = st.executeQuery()) {
                while (r.next()) {
                    ids.add(r.getString(1));
                }
            }
        }
        return ids;
    }
}
