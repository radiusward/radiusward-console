/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.operator.Operators;
import jakarta.inject.Inject;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Active sessions' change of authorization: the attributes each choice sends, by the NAS's vendor; what the NAS
 * answered, in words; sent by the session's key or to every session of its user, and each send in the audit log.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SessionCoaTest {

    @Inject
    SessionCoa coa;

    @Inject
    io.radiusward.console.audit.AuditLog audit;

    private static final Operators.Actor OTTO = new Operators.Actor("otto", "h", "198.51.100.7", Instant.now());

    private static Sessions.Session session(String key, String user) {
        return new Sessions.Session(key, "hotel", "a4:83:e7:00:11:22", "s-1", null, user, "3C-22-FB-91-0E-4A",
                "10.20.172.54", "81.2.69.161", Instant.now().minusSeconds(600), Instant.now(), 1, 2, "harbour");
    }

    @Test
    void eachChoiceIsSentAsItsAttributesForTheNasesVendor() {
        assertEquals("Tunnel-Type = VLAN, Tunnel-Medium-Type = IEEE-802, Tunnel-Private-Group-Id = \"130\"",
                SessionCoa.attributes("vlan", "aruba", "130", null, null, null).text());
        assertEquals("Tunnel-Type = VLAN, Tunnel-Medium-Type = IEEE-802, Tunnel-Private-Group-Id = \"guests\"",
                SessionCoa.attributes("vlan", "default", "guests", null, null, null).text(), "a VLAN's name");
        for (String bad : new String[] {"0", "4095", "\"x\"", "a b", ""}) {
            assertNull(SessionCoa.attributes("vlan", "default", bad, null, null, null).text(), bad);
        }
        assertEquals("Not disconnected: session s-1 of dora", SessionCoa.outcome("Disconnected session s-1 of dora", false));
        assertEquals("Changed the sessions of x", SessionCoa.outcome("Changed the sessions of x", true));
        assertEquals("Session-Timeout = 3600", SessionCoa.attributes("timeout", "default", "60", null, null, null)
                .text(), "minutes as seconds");
        assertNull(SessionCoa.attributes("timeout", "default", "0", null, null, null).text());
        assertNull(SessionCoa.attributes("timeout", "default", "525601", null, null, null).text(), "past a year");

        assertEquals("Mikrotik-Rate-Limit = \"5M/10M\"", SessionCoa.attributes("speed", "mikrotik", null, "10", "5",
                null).text(), "MikroTik: the user's upload first, as the router sees it");
        assertEquals("Mikrotik-Rate-Limit = \"5M/10M\"", SessionCoa.attributes("speed", "mikrotik-hotspot", null, "10",
                "5", null).text());
        assertEquals("Huawei-Input-Average-Rate = 5000000, Huawei-Output-Average-Rate = 10000000",
                SessionCoa.attributes("speed", "huawei", null, "10", "5", null).text(), "bits per second, input up");
        assertTrue(SessionCoa.attributes("speed", "cisco", null, "10", "5", null).problem().contains("Custom"),
                "a vendor without a number for it");
        assertNull(SessionCoa.attributes("speed", "mikrotik", null, "0", "5", null).text());

        assertEquals("Cisco-AVPair = \"subscriber:command=reauthenticate\"",
                SessionCoa.attributes("reauth", "cisco", null, null, null, null).text());
        assertTrue(SessionCoa.attributes("reauth", "aruba", null, null, null, null).problem().contains("Disconnect"));

        assertEquals("Filter-Id = \"guests\", Session-Timeout = 600", SessionCoa.attributes("custom", "default", null,
                null, null, "Filter-Id = \"guests\",\n\n  Session-Timeout = 600  \n").text(), "lines as one list");
        assertNull(SessionCoa.attributes("custom", "default", null, null, null, "  ").text());
        assertEquals("Choose what to change", SessionCoa.attributes(null, "default", null, null, null, null).problem());
    }

    @Test
    void whatTheNasAnsweredIsSaidInWords() {
        assertEquals("CoA-ACK from hotel", SessionCoa.answer("ack", "hotel", null, false));
        assertEquals("Disconnect-ACK from hotel", SessionCoa.answer("ack", "hotel", null, true));
        assertEquals("CoA-NAK from hotel · Error-Cause 503 Session-Context-Not-Found",
                SessionCoa.answer("nak", "hotel", 503, false));
        assertEquals("no answer from the NAS after its retries", SessionCoa.answer("timeout", null, null, false));
        assertEquals("hotel cannot be reached for CoA (no address or port for it)",
                SessionCoa.answer("unreachable", "hotel", null, false));
        assertEquals("", SessionCoa.errorCause(999));
    }

    @Test
    void aChangeGoesByTheSessionsKeyOrToEveryOneOfItsUserAndIsAudited() {
        FakeServerApi.COA_CALLS.clear();
        FakeServerApi.COA_BODIES.clear();
        String acked = "00000000-0000-0000-0000-000000000001";
        SessionCoa.Sent sent = coa.change(OTTO, session(acked, "dora"), "Session-Timeout = 3600", false);
        assertTrue(sent.ok(), sent.message());
        assertEquals("CoA-ACK from hotel", sent.message());
        assertEquals("POST /coa/update?session-key=" + acked, FakeServerApi.COA_CALLS.getLast());
        assertEquals("Session-Timeout = 3600", FakeServerApi.COA_BODIES.getLast(), "the attributes as the body");
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Changed session s-1 of dora on NAS"
                + " hotel (Session-Timeout = 3600): CoA-ACK from hotel")), "in the audit log with the answer");

        SessionCoa.Sent nak = coa.change(OTTO, session("00000000-0000-0000-0000-000000000002", "eli"),
                "Filter-Id = \"x\"", false);
        assertFalse(nak.ok());
        assertEquals("CoA-NAK from hotel · Error-Cause 503 Session-Context-Not-Found", nak.message());

        coa.change(OTTO, session(acked, "d.silva"), "Session-Timeout = 60", true);
        assertTrue(FakeServerApi.COA_CALLS.getLast().startsWith("POST /coa/update?user=d.silva&virtual-server=harbour")
                || FakeServerApi.COA_CALLS.getLast().startsWith("POST /coa/update?virtual-server=harbour&user=d.silva"),
                "every session of its user: " + FakeServerApi.COA_CALLS.getLast());

        SessionCoa.Sent refused = coa.change(OTTO, session(acked, "dora"), "No-Such-Attribute = 1", false);
        assertFalse(refused.ok());
        assertEquals("request body: no attribute No-Such-Attribute", refused.fieldProblem(),
                "the servers' reason, for the form");

        SessionCoa.Sent off = coa.disconnect(OTTO, session(acked, "dora"));
        assertEquals("Disconnect-ACK from hotel", off.message());
        assertEquals("POST /coa/disconnect?session-key=" + acked, FakeServerApi.COA_CALLS.getLast());
        assertEquals("the session has ended already: nothing was sent",
                coa.disconnect(OTTO, session("00000000-0000-0000-0000-000000000009", "x")).message());
    }
}
