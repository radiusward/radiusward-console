/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.bulk.BulkRun;
import io.radiusward.console.bulk.BulkRuns;
import io.radiusward.console.operator.Operators;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Active sessions' bulk actions: each session sent to by its key, paced, counted by what its NAS answered; stopped on
 * request or when the servers refuse what is sent; one at a time; one audit entry.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class BulkCoaTest {

    @Inject
    BulkCoa bulk;

    @Inject
    BulkRuns runs;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    private static final Operators.Actor OTTO = new Operators.Actor("otto", "h", "198.51.100.7", Instant.now());

    /** A key the fake servers answer with: ...1 ACK, ...2 NAK, anything else no session (ended already). */
    private static String key(int n, int last) {
        return String.format("00000000-0000-0000-0000-%011d%d", n, last);
    }

    private BulkRun finished(String id) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            BulkRun r = runs.find(id).orElseThrow();
            if (!"running".equals(r.state())) {
                return r;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("still running: " + runs.find(id));
    }

    /** The audit log's entries once the run's own is there: it is written just after the run is saved as ended. */
    private List<AuditEntry> auditedOnce(String start) throws InterruptedException {
        for (int i = 0; i < 300 && audit.recent(50).stream().noneMatch(e -> e.sentence().startsWith(start)); i++) {
            Thread.sleep(20);
        }
        return audit.recent(50);
    }

    @Test
    void eachSessionIsSentToPacedAndCountedByItsAnswerWithOneAuditEntry() throws Exception {
        FakeServerApi.COA_CALLS.clear();
        List<String> keys = List.of(key(1, 1), key(2, 2), key(3, 9), key(4, 1), key(5, 1), key(6, 1), key(7, 1),
                key(8, 1), key(9, 1), key(10, 1), key(11, 1));
        long begin = System.nanoTime();
        BulkCoa.Started s = bulk.start(OTTO, "Session-Timeout = 600", "NAS client hotel", "harbour", keys);
        assertNull(s.problem(), s.problem());
        BulkRun r = finished(s.id());
        long millis = (System.nanoTime() - begin) / 1_000_000;
        assertEquals("done", r.state());
        assertEquals(11, r.sent());
        assertEquals(9, r.ack());
        assertEquals(1, r.nak());
        assertEquals(1, r.gone());
        assertEquals(20, bulk.rate(), "the test profile's rate");
        assertTrue(millis >= 490, "11 sessions at 20 a second: 10 intervals of 50 ms at least: " + millis);
        assertTrue(FakeServerApi.COA_CALLS.stream().filter(c -> c.startsWith("POST /coa/update?session-key="))
                .count() >= 11, "each by its key");
        assertEquals(1, auditedOnce("Changed the sessions of NAS client hotel").stream()
                .filter(e -> e.sentence().startsWith("Changed the sessions of NAS client hotel (Session-Timeout = 600):"
                        + " 11 of 11 sent, 9 ACK, 1 NAK, 0 no answer, 1 ended already")).count(), "one audit entry, with the counts");
    }

    @Test
    void aNasSlowToAnswerDoesNotSlowTheRun() throws Exception {
        List<String> slow = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            slow.add(key(i, 8)); // each answered after 400 ms
        }
        long begin = System.nanoTime();
        BulkRun r = finished(bulk.start(OTTO, null, "NAS client slow", null, slow).id());
        long millis = (System.nanoTime() - begin) / 1_000_000;
        assertEquals(8, r.ack());
        assertTrue(millis < 1_800, "sent at the rate, answers awaited side by side: one after another would take 3,200"
                + " ms at least, this took " + millis);
    }

    @Test
    void attributesTheServersRefuseStopTheRunAtTheFirstSession() throws Exception {
        BulkCoa.Started s = bulk.start(OTTO, "No-Such-Attribute = 1", "virtual server harbour", "harbour",
                List.of(key(1, 1), key(2, 1), key(3, 1)));
        BulkRun r = finished(s.id());
        assertEquals("stopped", r.state());
        assertTrue(r.sent() <= 2, "not sent to the others, which would be refused alike: " + r.sent());
        assertTrue(r.note().contains("No-Such-Attribute"), r.note());
        assertTrue(r.stateText().startsWith("stopped: the RADIUS servers refused it"), r.stateText());
    }

    @Test
    void aRunStopsWhenAskedAndOnlyOneRunsAtATime() throws Exception {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            many.add(key(i, 1));
        }
        BulkCoa.Started s = bulk.start(OTTO, null, "started today", null, many);
        assertNotNull(s.id());
        assertEquals("Another bulk action is running: wait for it, or stop it.",
                bulk.start(OTTO, null, "started today", null, List.of(key(1, 1))).problem());
        Thread.sleep(150);
        assertTrue(bulk.stop(s.id()));
        BulkRun r = finished(s.id());
        assertEquals("stopped", r.state());
        assertTrue(r.sent() > 0 && r.sent() < 300, "stopped: no more sent: " + r.sent());
        assertEquals(r.sent(), r.ack() + r.nak() + r.noAnswer() + r.gone(), "every one sent answered before it ends");
        assertNull(r.note(), "by an operator");
        assertTrue(r.stateText().startsWith("stopped by an operator after "), r.stateText());
        assertTrue(auditedOnce("Disconnected the sessions of started today").stream()
                .anyMatch(e -> e.sentence().startsWith("Disconnected the sessions of started"
                + " today") && e.sentence().endsWith("; stopped by an operator")));
        assertEquals("No session matches the filter any more.", bulk.start(OTTO, null, "x", null, List.of()).problem());
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= BulkCoa.MAX; i++) {
            tooMany.add(key(i, 1));
        }
        assertEquals("More than 10000 sessions match: narrow the filter.",
                bulk.start(OTTO, null, "x", null, tooMany).problem());
    }

    @Test
    void aRunItsConsoleLeftReadsAsInterrupted() {
        Instant long_ago = Instant.now().minusSeconds(120);
        BulkRun left = new BulkRun("r1", "otto", "disconnect", null, "NAS client hotel", null, 100, 40, 38, 1, 1, 0,
                "running", long_ago, long_ago, null, null);
        assertTrue(left.interrupted());
        assertTrue(!left.running(), "not running: nobody sends for it any more");
        assertEquals("interrupted: the console stopped after 40 of 100", left.stateText());
        assertEquals(40, left.percent());
        BulkRun fresh = new BulkRun("r2", "otto", "disconnect", null, "x", null, 10, 1, 1, 0, 0, 0, "running",
                Instant.now(), Instant.now(), null, null);
        assertTrue(fresh.running());
        assertEquals("matching “guest”, virtual server harbour, NAS client hotel, started today",
                SessionsResource.words(new Sessions.Filter("guest", "harbour", "hotel", "today", 0)));
        assertTrue(!SessionsResource.narrowed(new Sessions.Filter("", "", "", "", 0)), "no filter: never all at once");
        assertTrue(SessionsResource.narrowed(new Sessions.Filter("", "", "", "hour", 0)));
    }
}
