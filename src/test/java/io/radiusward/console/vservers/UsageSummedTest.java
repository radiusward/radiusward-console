/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Usage per user from the sink's monthly sums (schema version 12) gives exactly what the sessions give, in every time
 * zone: the UTC months from the sums, the hours at each end from the sessions.
 */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class UsageSummedTest {

    @Test
    void theMonthlySumsGiveWhatTheSessionsGiveInEveryTimeZone() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("usage_summed_test");
        try {
            TestDatabase.sql(db, "SET search_path TO usage_summed_test;"
                    + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, user_name text, started_at"
                    + " timestamptz, last_received_at timestamptz NOT NULL, stopped_at timestamptz, session_seconds"
                    + " bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, virtual_server text);"
                    // sessions every 37 minutes from 25 November to 6 December (UTC), across a month's end in every zone
                    + " INSERT INTO accounting_session SELECT md5(g::text)::uuid,"
                    + " CASE WHEN g % 41 = 0 THEN NULL ELSE 'u' || (g % 23) END,"
                    + " CASE WHEN g % 53 = 0 THEN NULL ELSE timestamptz '2026-11-25 00:00Z' + g * interval '37 min' END,"
                    + " timestamptz '2026-11-25 00:00Z' + g * interval '37 min' + interval '50 min',"
                    + " CASE WHEN g % 3 = 0 THEN NULL ELSE timestamptz '2026-11-25 00:00Z' + g * interval '37 min'"
                    + "   + interval '50 min' END,"
                    + " CASE WHEN g % 5 = 0 THEN NULL ELSE 3000 + g END, g * 1000, g * 7000,"
                    + " CASE WHEN g % 4 = 0 THEN 'harbour' ELSE 'default' END"
                    + " FROM generate_series(1, 450) g");
            List<AccountingData.UsageFilter> filters = List.of(
                    filter("2026-11", "", ""),
                    filter("2026-12", "", ""),
                    filter("2026-12", "harbour", ""),
                    filter("2026-12", "", "u1"),
                    new AccountingData.UsageFilter("custom", "", "", "", LocalDate.of(2026, 11, 20),
                            LocalDate.of(2026, 12, 10), "user", 0),
                    // November and December whole: with only November summed, December comes from its sessions
                    new AccountingData.UsageFilter("custom", "", "", "", LocalDate.of(2026, 11, 1),
                            LocalDate.of(2026, 12, 31), "data", 0),
                    new AccountingData.UsageFilter("custom", "", "", "", LocalDate.of(2026, 11, 29),
                            LocalDate.of(2026, 12, 2), "user", 0));
            try (Connection c = db.getConnection()) {
                // the console's sums of the two months, made by its background job's own query
                io.radiusward.console.usage.UsageMonths both = new io.radiusward.console.usage.MemoryUsageMonths();
                io.radiusward.console.usage.UsageMonths november = new io.radiusward.console.usage.MemoryUsageMonths();
                for (LocalDate m : List.of(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1))) {
                    both.store(m, io.radiusward.console.usage.UsageMonthsJob.sum(c, m), java.time.Instant.now());
                }
                november.store(LocalDate.of(2026, 11, 1), io.radiusward.console.usage.UsageMonthsJob.sum(c,
                        LocalDate.of(2026, 11, 1)), java.time.Instant.now());
                for (String z : List.of("UTC", "Europe/Berlin", "America/New_York", "Asia/Kolkata",
                        "Pacific/Kiritimati", "Pacific/Pago_Pago")) {
                    ZoneId zone = ZoneId.of(z);
                    for (AccountingData.UsageFilter f : filters) {
                        String what = z + " " + f;
                        List<AccountingData.Usage> sessions = AccountingData.usage(c, f, zone, 1000, false, null);
                        for (io.radiusward.console.usage.UsageMonths store : List.of(both, november)) {
                            AccountingData.Cached cached = AccountingData.cachedFor(store, f, zone);
                            assertEquals(text(sessions), text(AccountingData.usage(c, f, zone, 1000, false, cached)),
                                    what + (store == both ? ", both months summed" : ", December from its sessions"));
                            assertEquals(AccountingData.usageTotals(c, f, zone, false, null),
                                    AccountingData.usageTotals(c, f, zone, false, cached), what);
                        }
                    }
                    assertNotNull(AccountingData.cachedFor(both, filters.get(1), zone), "a month is read from the sums: " + z);
                    AccountingData.Cached mixed = AccountingData.cachedFor(november, filters.get(filters.size() - 2), zone);
                    assertTrue(mixed != null && mixed.months().size() == 1,
                            "the two months, one of them summed: a mix is tested in " + z);
                    assertNull(AccountingData.cachedFor(both, filters.getLast(), zone),
                            "four days hold no whole month: the sessions answer");
                }
                // and a sort the sums take as the sessions do
                AccountingData.UsageFilter byData = new AccountingData.UsageFilter("2026-12", "", "", "", null, null,
                        "data", 0);
                assertEquals(text(AccountingData.usage(c, byData, ZoneId.of("Europe/Berlin"), 5, false, null)),
                        text(AccountingData.usage(c, byData, ZoneId.of("Europe/Berlin"), 5, false,
                                AccountingData.cachedFor(both, byData, ZoneId.of("Europe/Berlin")))));
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA IF EXISTS usage_summed_test CASCADE");
        }
    }

    private static AccountingData.UsageFilter filter(String month, String vs, String q) {
        return new AccountingData.UsageFilter(month, vs, q, "", null, null, "user", 0);
    }

    private static String text(List<AccountingData.Usage> rows) {
        StringBuilder out = new StringBuilder();
        rows.forEach(u -> out.append(u.user()).append(' ').append(u.virtualServer()).append(' ').append(u.sessions())
                .append(' ').append(u.seconds()).append(' ').append(u.down()).append(' ').append(u.up()).append('\n'));
        return out.toString();
    }
}
