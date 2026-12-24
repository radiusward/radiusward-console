/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Accounting's tabs without the accounting database: in the menu, linked to each other, saying where records come from. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class AccountingPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.105." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    @Test
    void eachTabIsThereLinkedToTheOthersAndSaysWhereRecordsComeFrom() {
        String viewer = session("vera");
        for (String[] tab : new String[][] {{"/accounting", "Raw records"}, {"/accounting/sessions", "Ended sessions"},
                {"/accounting/usage", "Usage per user"}}) {
            String page = given().cookie(SessionTokens.COOKIE, viewer).when().get(tab[0] + "?vs=harbour").then()
                    .statusCode(200).extract().asString();
            assertTrue(page.contains("aria-current=\"true\">" + tab[1] + "</a>"), tab[1] + " is this tab: " + page);
            assertTrue(page.contains("href=\"/accounting/tacacs?vs=harbour\"")
                    && page.contains("href=\"/accounting/sessions?vs=harbour\""), "the tabs keep the virtual server");
            assertTrue(page.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>"), tab[1]);
            assertTrue(page.contains("href=\"/accounting\""), "Accounting in the navigation");
            assertTrue(page.indexOf(">Ended sessions</a>") < page.indexOf(">Raw records</a>"), "sessions first");
        }
        for (String export : new String[] {"/accounting/export", "/accounting/sessions/export",
                "/accounting/usage/export"}) {
            assertEquals(503, given().cookie(SessionTokens.COOKIE, viewer).when().get(export).then().extract()
                    .statusCode(), export);
        }
        given().redirects().follow(false).when().get("/accounting").then().statusCode(302);
    }

    @Test
    void filtersAreKeptInLinksAndBadValuesFallBack() {
        assertEquals("nas=ap+1&type=stop&vs=harbour", AccountingResource.query(Map.of("type", "stop", "nas", "ap 1",
                "vs", "harbour", "window", "")));
        AccountingData.RecordFilter f = new AccountingData.RecordFilter("bogus", null, null, "year", null, null);
        assertEquals("", f.type());
        assertEquals("today", f.window(), "not a window it knows: today, as when none is asked");
        AccountingData.EndedFilter e = new AccountingData.EndedFilter(null, "bogus", null, null, "year", -3);
        assertEquals("", e.how());
        assertEquals("today", e.window());
        assertEquals(0, e.page());
        assertEquals("", new AccountingData.UsageFilter("2026-13", null, null).month(), "not a month: this one");
        assertEquals("2026-11", new AccountingData.UsageFilter("2026-11", null, null).month());
        assertEquals("November 2026", AccountingResource.monthText(java.time.YearMonth.of(2026, 11)));
        assertEquals("User-Request", AccountingData.cause(1));
        assertEquals("cause 99", AccountingData.cause(99));
        assertTrue(AccountingData.anonymous("alice").matches("user-[0-9a-f]{12}"));
        assertEquals(AccountingData.anonymous("alice"), AccountingData.anonymous("alice"), "stable: the same code");
    }
}
