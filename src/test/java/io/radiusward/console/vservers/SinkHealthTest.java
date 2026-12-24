/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** How the sinks fare (GET /sinks), in words and on the virtual server's Accounting tab. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SinkHealthTest {

    @Inject
    SinkHealth health;

    private static final AtomicInteger NEXT = new AtomicInteger();
    private static final String DEFAULT_SINKS = FakeServerApi.SINKS.get();

    @AfterEach
    void reset() {
        FakeServerApi.SINKS.set(DEFAULT_SINKS);
    }

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.106." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    @Test
    void eachSinkIsSaidInWordsAndARequiredOneBehindIsCalledOut() {
        SinkHealth.Health h = health.read();
        assertNull(h.problem());
        assertEquals(2, h.sinks().size());
        assertEquals("caught up", h.sinks().get(0).stateText());
        assertEquals("12 KB of the log behind", h.sinks().get(1).stateText());
        assertFalse(h.anyHoldsBack(), "the one behind is optional");
        assertEquals("warn", h.sinks().get(1).tone());

        FakeServerApi.SINKS.set("{\"logPosition\":9000,\"sinks\":[{\"name\":\"pg\",\"required\":true,\"detached\":false,"
                + "\"resync\":false,\"behindBytes\":3145728,\"caughtUp\":false,\"leaseHeld\":true}]}");
        SinkHealth.Health behind = health.read();
        assertTrue(behind.anyHoldsBack(), "required and behind: answers may be held back");
        assertEquals("3.0 MB of the log behind", behind.sinks().getFirst().stateText());
        assertEquals("bad", behind.sinks().getFirst().tone());

        FakeServerApi.SINKS.set(null);
        assertEquals("The RADIUS servers are from before GET /sinks: they do not say how the sinks fare.",
                health.read().problem());
    }

    @Test
    void retentionReadsAsPeopleSayIt() {
        assertEquals("for good", SinkHealth.Kept.duration(0));
        assertEquals("90 days", SinkHealth.Kept.duration(90L * 86_400));
        assertEquals("1 day", SinkHealth.Kept.duration(86_400));
        assertEquals("12 hours", SinkHealth.Kept.duration(12L * 3600));
        assertEquals("not kept (sessions only)", new SinkHealth.Kept("pg", "sessions", 0, 0, 0).eventsText());
        SinkHealth.Sink detached = new SinkHealth.Sink("k", true, true, false, 99, false, false);
        assertEquals("detached: it gets nothing until it is attached again", detached.stateText());
        assertFalse(detached.holdsBack(), "a detached sink holds nothing back");
    }

    @Test
    void theVirtualServersAccountingTabSaysHowEachSinkFares() {
        String page = given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/vservers/harbour/acct").then()
                .statusCode(200).extract().asString();
        assertTrue(page.contains("<span class=\"mono\">pg</span> <span class=\"badge ok\">caught up</span>")
                && page.contains("<span class=\"badge warn\">12 KB of the log behind</span>"), page);
        assertTrue(!page.contains("the console shows neither yet"), "the note it replaces");
    }
}
