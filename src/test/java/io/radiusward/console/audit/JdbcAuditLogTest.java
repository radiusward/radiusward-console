/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcAuditLogTest {

    @Test
    void entriesAreKeptWithTheirDetailsAndReadNewestFirst() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("audit_test");
        JdbcAuditLog log = new JdbcAuditLog(db);
        Instant t0 = Instant.parse("2026-12-14T09:58:01Z");
        log.record(new AuditEntry(t0, null, "10.8.0.77", AuditEntry.Kind.SECURITY, "Sign-in", "operator", "noc-night", null,
                "Wrong password for noc-night (5th try; locked for 15 min)", Map.of("try", "5")));
        log.record(new AuditEntry(t0.plusSeconds(60), "otto", "2001:db8::14", AuditEntry.Kind.SIGN_IN, "Sign-in", "operator", "otto", null,
                "Logged in", Map.of("browser", "Firefox \"133\"")));

        List<AuditEntry> recent = log.recent(10);
        assertEquals(List.of("Logged in", "Wrong password for noc-night (5th try; locked for 15 min)"),
                recent.stream().map(AuditEntry::sentence).toList());
        assertEquals("2001:db8::14", recent.get(0).actorAddress());
        assertEquals(AuditEntry.Kind.SIGN_IN, recent.get(0).kind());
        try (Connection c = db.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT details->>'browser' FROM console_audit WHERE actor = 'otto'")) {
            rs.next();
            assertEquals("Firefox \"133\"", rs.getString(1));
        }
    }

    @Test
    void searchPagesGetsDetailsAndPurges() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("audit_search_test");
        JdbcAuditLog log = new JdbcAuditLog(db);
        Instant t0 = Instant.parse("2026-12-14T09:00:00Z");
        // entries are recorded as things happen, so ids follow time (the list and its paging go by id)
        log.record(new AuditEntry(t0.minus(java.time.Duration.ofDays(500)), "system", null, AuditEntry.Kind.DELETE, "Operators",
                null, null, null, "Ancient", Map.of()));
        for (int i = 0; i < 5; i++) {
            log.record(new AuditEntry(t0.plusSeconds(i), "ada", "10.8.0.11", AuditEntry.Kind.CHANGE, "Operators", "operator", "otto",
                    null, "Change " + i + " 100%_done", Map.of("roleBefore", "viewer", "roleAfter", "operator")));
        }
        log.record(new AuditEntry(t0.plusSeconds(10), null, "10.8.0.77", AuditEntry.Kind.SECURITY, "Sign-in", "operator", "noc",
                null, "Wrong password for noc (1st try)", Map.of("try", "1")));

        AuditLog.Query all = new AuditLog.Query(java.util.Set.of(), null, null, null, null, null, null, null, null, 3);
        List<AuditLog.Stored> first = log.search(all);
        assertEquals(List.of("Wrong password for noc (1st try)", "Change 4 100%_done", "Change 3 100%_done"),
                first.stream().map(s -> s.entry().sentence()).toList());
        List<AuditLog.Stored> next = log.search(all.withLimit(3, first.getLast().id()));
        assertEquals("Change 2 100%_done", next.getFirst().entry().sentence());
        assertEquals(7, log.count(all));

        assertEquals(1, log.count(new AuditLog.Query(java.util.Set.of(AuditEntry.Kind.SECURITY), null, null, null, null, null, null, null, null, 9)));
        assertEquals(1, log.count(new AuditLog.Query(java.util.Set.of(), AuditLog.Query.FAILED, null, null, null, null, null, null, null, 9)));
        assertEquals(1, log.count(new AuditLog.Query(java.util.Set.of(), null, null, null, "10.8.0.77", null, null, null, null, 9)));
        assertEquals(5, log.count(new AuditLog.Query(java.util.Set.of(), null, null, null, null, "100%_", null, null, null, 9)),
                "% and _ are searched as text");
        assertEquals(0, log.count(new AuditLog.Query(java.util.Set.of(), null, null, null, null, "100%x", null, null, null, 9)));
        assertEquals(6, log.count(new AuditLog.Query(java.util.Set.of(), null, null, null, null, null, t0.minusSeconds(1), null, null, 9)));

        AuditLog.Stored withDetails = log.get(first.get(1).id()).orElseThrow();
        assertEquals(Map.of("roleBefore", "viewer", "roleAfter", "operator"), withDetails.entry().details());
        assertEquals(List.of("ada", "system"), log.actors());
        assertEquals(List.of("Operators", "Sign-in"), log.areas());

        assertEquals(1, log.purgeBefore(t0.minus(java.time.Duration.ofDays(400))));
        assertEquals(6, log.count(all));
        log.record(new AuditEntry(t0, "ada", null, AuditEntry.Kind.CHANGE, "Users", "device", "001ba944207f", null,
                "Blocked device 001ba944207f", Map.of()));
        for (String mac : new String[] {"00:1B:a9:44:20:7f", "00-1b-a9-44-20-7f", "001b.a944.207f", "001BA944207F"}) {
            assertEquals(1, log.count(new AuditLog.Query(java.util.Set.of(), null, null, null, null, mac, null, null, null, 9)), mac);
        }
    }

    @Test
    void theSearchUsesTheTrigramIndexAndTheCountStopsAtTheCap() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("audit_index_test");
        JdbcAuditLog log = new JdbcAuditLog(db);
        Instant t0 = Instant.parse("2026-12-14T09:00:00Z");
        for (int i = 0; i < 30; i++) {
            log.record(new AuditEntry(t0.plusSeconds(i), "ada", "10.8.0.11", AuditEntry.Kind.CHANGE, "Operators", "operator", "otto",
                    null, "Change " + i, Map.of()));
        }
        AuditLog.Query all = new AuditLog.Query(java.util.Set.of(), null, null, null, null, null, null, null, null, 9);
        assertEquals(30, log.count(all));
        assertEquals(11, log.count(all, 11), "stops at the cap");
        assertEquals(30, log.count(all, 10_001));
        try (Connection c = db.getConnection();
                Statement s = c.createStatement()) {
            s.execute("SET enable_seqscan = off");
            StringBuilder plan = new StringBuilder();
            try (ResultSet rs = s.executeQuery("EXPLAIN SELECT id FROM console_audit WHERE " + JdbcAuditLog.SEARCHED
                    + " ILIKE '%rare words%'")) {
                while (rs.next()) {
                    plan.append(rs.getString(1)).append('\n');
                }
            }
            assertTrue(plan.toString().contains("console_audit_search"), "the query's text is the index's expression:\n" + plan);
        }
    }

    @Test
    void detailsComeBackInTheOrderTheyWereWritten() throws Exception {
        JdbcAuditLog log = new JdbcAuditLog(TestDatabase.migrated("audit_order_test"));
        Map<String, String> written = new java.util.LinkedHashMap<>();
        written.put("kind", "Security");
        written.put("period", "last 7 days");
        written.put("who", "failed sign-ins");
        written.put("area", "Operators");
        written.put("search", "\"otto\"");
        log.record(new AuditEntry(Instant.parse("2026-12-14T09:00:00Z"), "ada", null, AuditEntry.Kind.SECURITY, "Audit log",
                null, null, null, "Exported 1 audit entry as CSV", written));
        long id = log.search(new AuditLog.Query(java.util.Set.of(), null, null, null, null, null, null, null, null, 9))
                .getFirst().id();
        assertEquals(java.util.List.copyOf(written.keySet()),
                java.util.List.copyOf(log.get(id).orElseThrow().entry().details().keySet()));
    }

    /** What Settings says a shorter time to keep would delete. */
    @Test
    void theEntriesBeforeADayAreCounted() throws Exception {
        java.time.Instant t = java.time.Instant.parse("2026-12-01T00:00:00Z");
        var db = io.radiusward.console.TestDatabase.migrated("audit_count_test");
        JdbcAuditLog log = new JdbcAuditLog(db);
        for (int day = 0; day < 3; day++) {
            log.record(new AuditEntry(t.plus(java.time.Duration.ofDays(day)), "ada", null, AuditEntry.Kind.CHANGE, "Settings",
                    null, null, null, "entry " + day, java.util.Map.of()));
        }
        assertEquals(0, log.countBefore(t), "not the one at that very moment");
        assertEquals(2, log.countBefore(t.plus(java.time.Duration.ofDays(2))));
        assertEquals(2, log.purgeBefore(t.plus(java.time.Duration.ofDays(2))), "as many as are then deleted");
        assertEquals(0, log.countBefore(t.plus(java.time.Duration.ofDays(2))));
    }
}
