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
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The parts of Accounting the mockups have beyond lists: search, a custom time, a record opened with its attributes,
 * groups from the authentication log and a custom usage period, against the sink's and the log's tables in PostgreSQL.
 */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class AccountingDetailTest {

    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final UUID E1 = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

    @Test
    void recordsAreSearchedOpenedAndTheOtherTabsTakeACustomTimeAndGroups() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("accounting_detail_test");
        int hall = TacacsLog.fnv1a("ap-hall-03");
        Map<Integer, String> names = Map.of(hall, "ap-hall-03");
        try {
            TestDatabase.sql(db, "CREATE TABLE accounting_event (commit_day date NOT NULL, event_id uuid NOT NULL,"
                    + " log_position bigint NOT NULL, received_at timestamptz NOT NULL, source_event_at timestamptz,"
                    + " nas_id integer NOT NULL, server_id integer NOT NULL, session_key uuid, acct_session_id text,"
                    + " status_type smallint NOT NULL, session_seconds bigint, input_octets bigint NOT NULL,"
                    + " output_octets bigint NOT NULL, user_name text, framed_ip inet, nas_ip inet,"
                    + " calling_station_id text, terminate_cause integer, attributes jsonb, nas_device text,"
                    + " virtual_server text DEFAULT 'default', PRIMARY KEY (commit_day, event_id));"
                    + " INSERT INTO accounting_event VALUES"
                    + " (current_date, '" + E1 + "', 10, now() - interval '10 minutes',"
                    + " now() - interval '10 minutes' - interval '1500 milliseconds', " + hall + ", 2, gen_random_uuid(),"
                    + " 'A1', 3, 5280, 359000000, 3600000000, 'c.dupont', '10.21.14.204', '10.0.4.17',"
                    + " '84-63-B0-E4-B2-BA', null, '{\"Cisco-AVPair\": [\"ip:vrf=guest\"], \"NAS-Port\": [12]}',"
                    + " null, 'default'),"
                    + " (current_date, gen_random_uuid(), 11, now() - interval '2 hours', null, " + hall + ", 1, null,"
                    + " 'B7', 1, null, 0, 0, 'f.rossi', null, null, null, null, null, null, 'default');"
                    + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                    + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, started_at"
                    + " timestamptz, last_received_at timestamptz NOT NULL, stopped_at timestamptz, session_seconds"
                    + " bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, close_cause smallint NOT"
                    + " NULL DEFAULT 0, terminate_cause integer, nas_device text, virtual_server text DEFAULT"
                    + " 'default');"
                    + " INSERT INTO accounting_session VALUES"
                    + " (gen_random_uuid(), " + hall + ", 'S-NEW', 'c.dupont', null, null, now() - interval '40 minutes',"
                    + " now() - interval '10 minutes', now() - interval '10 minutes', 1800, 10, 900, 0, 1, null, 'default'),"
                    + " (gen_random_uuid(), " + hall + ", 'S-OLD', 'f.rossi', null, null, now() - interval '3 hours',"
                    + " now() - interval '2 hours', now() - interval '2 hours', 3600, 5, 50, 0, 1, null, 'default');"
                    + " CREATE TABLE auth_log (id bigserial, authdate timestamptz NOT NULL, username text,"
                    + " virtual_server text, reply text, store text, groups text, reply_summary text);"
                    + " INSERT INTO auth_log (authdate, username, virtual_server, reply, store, groups) VALUES"
                    + " (now() - interval '50 minutes', 'c.dupont', 'default', 'Access-Accept', 'users', 'guest'),"
                    + " (now() - interval '41 minutes', 'c.dupont', 'default', 'Access-Accept', 'users', 'staff,vpn'),"
                    + " (now() - interval '40 minutes', 'c.dupont', 'default', 'Access-Reject', 'users', 'banned'),"
                    + " (now() - interval '3 hours', 'f.rossi', 'default', 'Access-Accept', 'users', null)");
            Instant now = Instant.now();
            try (Connection c = db.getConnection()) {
                // part of a user, a MAC however written, an address, a session id: when asked
                for (String q : List.of("dupont", "84:63:b0:e4", "8463.b0e4", "10.21.14", "A1")) {
                    AccountingData.RecordFilter part = new AccountingData.RecordFilter(q, "", "", "", "today", null, null,
                            "", null, true);
                    assertEquals("part", part.searchKind(), q);
                    assertEquals(List.of(10L), positions(c, part, names), q);
                }
                // without: a user's exact name or a whole MAC (through their sessions), an address or a range
                assertEquals("user", search("dupont", "today", null, null).searchKind());
                assertEquals(List.of(), positions(c, search("dupont", "today", null, null), names),
                        "part of a name is not searched unless asked");
                assertEquals("mac", search("8463.b0e4.b2ba", "today", null, null).searchKind());
                assertEquals("8463b0e4b2ba", AccountingData.wholeMac("84-63-B0-E4-B2-BA"));
                assertEquals("address", search("10.21.14.204", "today", null, null).searchKind());
                assertEquals(List.of(10L), positions(c, search("10.21.14.204", "today", null, null), names));
                assertEquals("address", search("2001:db8::1", "today", null, null).searchKind());
                assertEquals("user", search("deadbeef", "today", null, null).searchKind(), "not a whole MAC");
                assertEquals("user", search("10.21.14", "today", null, null).searchKind(),
                        "not 10.21.0.14, as Java reads three parts");
                assertEquals(List.of(), positions(c, search("nobody", "7d", null, null), names));
                assertFalse(search("dupont", "15m", null, null).live(), "a search does not follow new records");
                assertTrue(new AccountingData.RecordFilter("", "", "", "15m", "", null).live());
                // a custom time: from and to
                assertEquals(List.of(10L), positions(c, search("", "custom", now.minus(Duration.ofMinutes(30)), null),
                        names));
                assertEquals(List.of(11L), positions(c, search("", "custom", now.minus(Duration.ofHours(3)),
                        now.minus(Duration.ofHours(1))), names), "before the chosen end only");

                // a record opened: when sent and committed, from where, all its attributes
                AccountingData.RecordDetail d = AccountingData.record(c, LocalDate.now(UTC), E1, names);
                assertEquals("1.5 s later", d.delayText());
                assertEquals("10.0.4.17", d.nasIp());
                assertEquals(2, d.serverId());
                assertEquals("A1", d.sessionId());
                assertEquals("3.6 GB", d.record().downText());
                Map<String, String> attrs = new java.util.LinkedHashMap<>();
                d.attributes().forEach(a -> attrs.put(a.name(), a.values()));
                assertEquals("\"c.dupont\"", attrs.get("User-Name"));
                assertEquals("Interim-Update", attrs.get("Acct-Status-Type"));
                assertEquals("\"84-63-B0-E4-B2-BA\"", attrs.get("Calling-Station-Id"));
                assertEquals("10.21.14.204", attrs.get("Framed-IP-Address"));
                assertEquals("3600000000", attrs.get("Acct-Output-Octets (with Gigawords)"));
                assertEquals("\"ip:vrf=guest\"", attrs.get("Cisco-AVPair"), "the rest, from the JSON column");
                assertEquals("12", attrs.get("NAS-Port"));
                assertEquals("User-Name", d.attributes().getFirst().name(), "the typed ones first");
                assertTrue(d.attributesText().contains("NAS-Port = 12\n"), d.attributesText());
                assertNull(AccountingData.record(c, LocalDate.now(UTC), UUID.randomUUID(), names), "not there");
                assertEquals(LocalDate.now(UTC) + "_" + E1, d.record().id());
                assertEquals(List.of(new AccountingData.Attribute("(not readable)", "{oops")),
                        AccountingData.attributes("{oops"));

                // ended sessions in a custom time
                assertEquals(List.of("S-NEW"), ended(c, new AccountingData.EndedFilter("", "", "", "", "custom",
                        now.minus(Duration.ofMinutes(30)), null, 0), names));
                assertEquals(List.of("S-OLD"), ended(c, new AccountingData.EndedFilter("", "", "", "", "custom",
                        now.minus(Duration.ofHours(4)), now.minus(Duration.ofHours(1)), 0), names));

                // usage: groups of the latest accepted login in the period, a group filter, a custom period
                LocalDate today = LocalDate.now(UTC);
                AccountingData.UsageFilter period = new AccountingData.UsageFilter("custom", "", "", "",
                        today.minusDays(1), today);
                List<AccountingData.Usage> rows = AccountingData.usage(c, period, UTC, 50, true);
                assertEquals(2, rows.size());
                Instant from = period.from(UTC);
                Instant to = period.to(UTC);
                Map<String, String> groups = new java.util.HashMap<>();
                AccountingData.withGroups(c, rows, from, to).forEach(u -> groups.put(u.user(), u.groups()));
                assertEquals("staff,vpn", groups.get("c.dupont"), "the latest accept's, not the reject's");
                assertNull(groups.get("f.rossi"), "in no group");
                assertEquals(List.of("guest", "staff", "vpn"), AccountingData.groupsSeen(c, from, to),
                        "accepted logins' groups only");
                assertEquals(List.of("c.dupont"), AccountingData.usage(c, new AccountingData.UsageFilter("custom", "",
                        "", "guest", today.minusDays(1), today), UTC, 50, true).stream().map(AccountingData.Usage::user)
                        .toList(), "in that group at an accepted login in the period, even if not at the latest");
                assertEquals(List.of(), AccountingData.usage(c, new AccountingData.UsageFilter("custom", "", "",
                        "banned", today.minusDays(1), today), UTC, 50, true), "a rejected login's group is not one");
                assertEquals(List.of(), AccountingData.usage(c, new AccountingData.UsageFilter("custom", "", "", "",
                        today.plusDays(1), today.plusDays(2)), UTC, 50, true), "nothing started in the future");
                assertTrue(AccountingData.usageCsv(AccountingData.withGroups(c, rows, from, to), false)
                        .contains(",\"staff,vpn\"\r\n") || AccountingData.usageCsv(AccountingData.withGroups(c, rows,
                                from, to), false).contains(",staff,vpn\r\n"), "groups in the CSV");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA accounting_detail_test CASCADE");
        }
    }

    private static AccountingData.RecordFilter search(String q, String window, Instant from, Instant to) {
        return new AccountingData.RecordFilter(q, "", "", "", window, from, to, "", null);
    }

    private static List<Long> positions(Connection c, AccountingData.RecordFilter f, Map<Integer, String> names)
            throws Exception {
        return AccountingData.records(c, f, UTC, names, 50).stream().map(AccountingData.Record::position).toList();
    }

    private static List<String> ended(Connection c, AccountingData.EndedFilter f, Map<Integer, String> names)
            throws Exception {
        List<Object> args = new java.util.ArrayList<>();
        String where = AccountingData.endedWhere(f, UTC, names, args);
        List<String> ids = new java.util.ArrayList<>();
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

    @Test
    void anIpv6PrefixReadsAsAnAddressNotAsBase64() {
        java.util.function.Function<byte[], String> prefix = raw -> AccountingData.ipv6Prefix(
                new io.vertx.core.json.JsonObject().put("base64", java.util.Base64.getEncoder().encodeToString(raw)));
        org.junit.jupiter.api.Assertions.assertEquals("2001:db8:a:100::/56",
                prefix.apply(new byte[] {0, 56, 0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0x0a, 0x01}));
        org.junit.jupiter.api.Assertions.assertEquals("2001:db8:ff:4::/64",
                prefix.apply(new byte[] {0, 64, 0x20, 0x01, 0x0d, (byte) 0xb8, 0, (byte) 0xff, 0, 4}));
        org.junit.jupiter.api.Assertions.assertEquals("::/0", prefix.apply(new byte[] {0, 0}));
        org.junit.jupiter.api.Assertions.assertEquals(null, prefix.apply(new byte[] {0, 64, 0x20}), "too short: as is");
        byte[] one = new byte[16];
        one[0] = (byte) 0xfe;
        one[1] = (byte) 0x80;
        one[15] = 1;
        org.junit.jupiter.api.Assertions.assertEquals("fe80::1", AccountingData.ipv6Text(one));
        byte[] mid = {0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1};
        org.junit.jupiter.api.Assertions.assertEquals("2001:db8::1:0:0:1", AccountingData.ipv6Text(mid),
                "the first of the longest runs of zeros, as RFC 5952 says");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(new AccountingData.Attribute(
                "Delegated-IPv6-Prefix", "2001:db8:a:100::/56")), AccountingData.attributes(
                        "{\"Delegated-IPv6-Prefix\":[{\"base64\":\"ADggAQ24AAoB\"}]}"), "in the panel too");
    }
}
