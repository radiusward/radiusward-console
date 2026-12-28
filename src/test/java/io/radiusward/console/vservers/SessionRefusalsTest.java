/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.bulk.BulkRun;
import io.radiusward.console.bulk.BulkRuns;
import io.radiusward.console.operator.Operators;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Disconnect, change and close when the servers refuse, are older, or do not answer; and the words for each. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SessionRefusalsTest {

    private static final Operators.Actor OTTO = new Operators.Actor("otto", "h", "198.51.100.7", Instant.now());
    private static final String KEY = "00000000-0000-0000-0000-000000000011";

    @Inject
    SessionCoa coa;

    @Inject
    BulkCoa bulk;

    @Inject
    BulkRuns runs;

    @AfterEach
    void mended() {
        FakeServerApi.COA_ANSWER.set(null);
    }

    private static Sessions.Session session() {
        return new Sessions.Session(KEY, "hotel", null, null, null, null, null, null, null, Instant.now(), Instant.now(),
                0, 0, "harbour");
    }

    private SessionCoa.Sent disconnect(String answer) {
        FakeServerApi.COA_ANSWER.set(answer);
        return coa.disconnect(OTTO, session());
    }

    @Test
    void aRequestTheServersDidNotTakeSaysWhy() {
        Map<String, String> said = Map.of("", Answer.NO_ANSWER, "401 {}", Answer.WRONG_COA_TOKEN, "404 {}",
                SessionCoa.NO_COA_API, "400 {\"error\":\"expected session-key or user\"}",
                "The RADIUS servers cannot reach one session by its key yet", "503 {\"error\":\"busy\"}",
                "The RADIUS servers answered 503: busy", "200 not json", Answer.NOT_THEIRS,
                "200 {broken", "The RADIUS servers' answer could not be read.");
        said.forEach((answer, words) -> {
            SessionCoa.Sent s = disconnect(answer);
            assertFalse(s.ok(), answer);
            assertTrue(s.message().startsWith(words), answer + ": " + s.message());
            assertTrue(s.unsent(), "no NAS was asked: " + answer);
            assertFalse(s.gone(), "nor is the session offered for closing: " + answer);
        });
        SessionCoa.Sent field = disconnect("400 {\"error\":\"no attribute X\"}");
        assertEquals("no attribute X", field.fieldProblem());
    }

    @Test
    void severalSessionsOfAUserAreAnsweredEach() {
        SessionCoa.Sent s = disconnect("200 {\"sessions\":[{\"nas\":\"a\",\"result\":\"timeout\"},"
                + "{\"nas\":\"b\",\"result\":\"ack\"},{\"nas\":\"c\",\"result\":\"unreachable\"}]}");
        assertTrue(s.ok(), "one did it");
        assertEquals(3, s.answers().size());
        assertFalse(s.gone(), "an answer came: nothing to close");
        assertFalse(disconnect("200 {}").unsent(), "ended already: not a failure of the servers");
    }

    @Test
    void aCloseTheServersDidNotMakeSaysWhy() {
        Map<String, String> said = Map.of("200 {\"sessions\":[]}", "from before closing a session (ADR 0082)", "404 {}",
                "not open any more", "409 {}", "state version 13", "401 {}", Answer.WRONG_COA_TOKEN,
                "500 {\"error\":\"broken\"}", "answered 500: broken", "", Answer.NO_ANSWER);
        said.forEach((answer, words) -> {
            FakeServerApi.COA_ANSWER.set(answer);
            SessionCoa.Closed c = coa.close(OTTO, session());
            assertFalse(c.ok(), answer);
            assertTrue(c.message().contains(words), answer + ": " + c.message());
        });
        FakeServerApi.COA_ANSWER.set("200 {\"result\":\"closed\"}");
        assertTrue(coa.close(OTTO, session()).ok(), "one without a user or an id too");
    }

    private BulkRun run(String answer) throws InterruptedException {
        FakeServerApi.COA_ANSWER.set(answer);
        BulkCoa.Started s = bulk.start(OTTO, null, "NAS client hotel", null,
                java.util.stream.IntStream.range(0, 30).mapToObj(i -> KEY).toList());
        assertNotNull(s.id(), s.problem());
        for (int i = 0; i < 500; i++) {
            BulkRun r = runs.find(s.id()).orElseThrow();
            if (!"running".equals(r.state())) {
                return r;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("still running");
    }

    @Test
    void aBulkRunStopsWhenTheServersTakeNone() throws Exception {
        for (Map.Entry<String, String> e : Map.of("401 {}", Answer.WRONG_COA_TOKEN, "404 {}", SessionCoa.NO_COA_API,
                "400 not json", "the RADIUS servers refused it: not json").entrySet()) {
            BulkRun r = run(e.getKey());
            assertEquals("stopped", r.state(), e.getKey());
            assertEquals(e.getValue(), r.note());
            assertEquals(0, r.noAnswer(), "no NAS was silent: none was asked");
            assertTrue(r.sent() < 30, "the others are not tried: " + r.sent());
        }
        BulkRun busy = run("503 {\"error\":\"busy\"}");
        assertEquals("done", busy.state());
        assertEquals(30, busy.noAnswer());
    }

    @Test
    void theErrorCausesHaveTheirNames() {
        for (int cause : new int[] {401, 402, 403, 404, 405, 406, 407, 501, 502, 503, 504, 505, 506, 507, 508}) {
            assertFalse(SessionCoa.errorCause(cause).isBlank(), "RFC 5176 names " + cause);
        }
        assertTrue(SessionCoa.errorCause(503).contains("Session-Context-Not-Found"));
    }

    private static Sessions.Session at(Integer type, String called, Instant started, Instant last) {
        return new Sessions.Session("k", "n", null, null, null, null, null, null, null, started, last, 1, 2, "default",
                called, null, type, null);
    }

    @Test
    void aSessionsWordsWithAndWithoutItsValues() {
        Sessions.Session none = at(null, null, null, null);
        assertEquals(List.of("—", "—", "—", "—"), List.of(none.durationText(), none.startedText(), none.startedShort(),
                none.lastUpdateText()));
        assertNull(none.quietText());
        assertNull(none.kindText());
        assertEquals("access point", none.stationWord());
        Instant old = Instant.now().minusSeconds(3 * 86_400);
        assertTrue(at(19, null, old, old).startedShort().matches("\\d{1,2} [A-Z][a-z]{2}"));
        assertNotNull(at(19, null, old, old).quietText());
        assertNull(at(19, null, old, Instant.now()).quietText());
        assertEquals("Wi‑Fi", at(19, null, old, old).kindText());
        assertEquals("Wired", at(15, null, old, old).kindText());
        assertEquals("switch", at(15, null, old, old).stationWord());
        assertEquals("VPN or PPP", at(5, null, old, old).kindText());
        assertEquals("device", at(5, "A4-83-E7-00-11-22", old, old).stationWord());
        assertNull(at(6, null, old, old).kindText());
        assertEquals("access point", at(6, "A4-83-E7-00-11-22:staff", old, old).stationWord(), "it named an SSID");
    }

    @Test
    void aDatabasesErrorIsSaidInWords() {
        for (String state : new String[] {"42P01", "22P02", "42703", "08006", "57014", null}) {
            String said = Sessions.problem(new SQLException("ERROR: relation x", state));
            assertFalse(said.isBlank(), state);
        }
    }

    @Test
    void whyALoginWasRefusedHasAHintForEachReasonTheServersGive() {
        for (String reason : List.of("which CHAP needs", "usage limit reached: daily", "Simultaneous-Use 1 reached",
                "usage counter unavailable", "IP pool unavailable", "IP pool has no free address", "no such pool guests",
                "no TOTP code")) {
            assertNotNull(LoginHints.hintFor(reason), reason);
        }
        assertNull(LoginHints.hintFor(null));
    }

    @Test
    void valuesThatAreNoRangeOrPrefixAreNotTakenForOne() {
        assertTrue(Sessions.isRange("10.0.0.0/8"));
        assertTrue(Sessions.isRange("2001:db8::/32"));
        for (String no : new String[] {"", "alice", "10.0.0.1/33", "999.1.1.1/8", "alice/8", "10.0.0.0/x"}) {
            assertFalse(Sessions.isRange(no), no);
        }
    }
}
