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
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Accounting's TACACS+ commands (the mockup accounting-tacacs.html) without the accounting database: in the menu, it
 * says how to give it one, and its export says why there is nothing; the CSV's fields.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class TacacsCommandsPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.103." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    @Test
    void aViewerFindsItInTheMenuAndIsToldWhereRecordsComeFrom() {
        String viewer = session("vera");
        String page = given().cookie(SessionTokens.COOKIE, viewer).when().get("/accounting/tacacs").then()
                .statusCode(200).extract().asString();
        assertTrue(page.contains("href=\"/accounting\"") && page.contains("aria-current=\"true\">TACACS+ commands</a>"),
                "Accounting in the navigation, this its tab");
        assertTrue(page.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>"), page);
        assertTrue(!page.contains("Export CSV"), "nothing to export");
        assertEquals(503, given().cookie(SessionTokens.COOKIE, viewer).when().get("/accounting/tacacs/export").then()
                .extract().statusCode());
        given().redirects().follow(false).when().get("/accounting/tacacs").then().statusCode(302);
    }

    @Test
    void aCsvFieldIsQuotedWhenItMustBeAndNeverAFormula() {
        assertEquals("", TacacsCommands.cell(null));
        assertEquals("plain", TacacsCommands.cell("plain"));
        assertEquals("\"a,b\"", TacacsCommands.cell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", TacacsCommands.cell("say \"hi\""));
        assertEquals("'=HYPERLINK(1)", TacacsCommands.cell("=HYPERLINK(1)"), "a spreadsheet reads it as text");
        assertEquals("'-1", TacacsCommands.cell("-1"));
        assertEquals("\"two\nlines\"", TacacsCommands.cell("two\nlines"));
        assertEquals("committed,user,device,virtual_server,from,privilege,command,record,task\r\n"
                + "2026-12-21T10:00:00Z,m.novak,core,default,,15,,start,1\r\n",
                TacacsCommands.csv(List.of(new TacacsCommands.Row(1, Instant.parse("2026-12-21T10:00:00Z"), "m.novak",
                        "core", "default", "", 15, "shell started", false, "start", "1"))));
        assertEquals("shell ended", TacacsCommands.withoutCommand("stop"));
        assertEquals("update", TacacsCommands.withoutCommand("update"));
        assertEquals("q=a+b&device=core&window=7d&before=5", AccountingTacacsResource.query(
                new TacacsCommands.Filter("a b", "", "core", "bogus", "7d", null, null, null), 5L, null, null));
    }
}
