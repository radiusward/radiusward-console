/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The Overview over the servers' API: by role, refreshed, paused, and while parts of it do not answer. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class OverviewPageTest {

    @Inject
    Overview overview;

    @BeforeEach
    @AfterEach
    void fresh() {
        FakeServerApi.BROKEN.clear();
        overview.forget();
    }

    private static String get(String who, String path) {
        return given().cookie(SessionTokens.COOKIE, session(who)).when().get(path).then().statusCode(200).extract()
                .asString();
    }

    @Test
    void anAdminGetsTheTeamsActionsAndAViewerTheirOwn() {
        String admin = get("ada", "/");
        assertTrue(admin.contains("What the team changed") && admin.contains("href=\"/audit\""), admin);
        assertFalse(admin.contains("changing them takes an admin"));
        String viewer = get("vera", "/");
        String content = viewer.substring(viewer.indexOf("id=\"overview\""));
        assertTrue(content.contains("What you changed"), content);
        assertFalse(content.contains("href=\"/audit\"") || content.contains("/settings#connections"), content);
    }

    @Test
    void theRefreshIsThePartAloneAndKeepsTheWindow() {
        String part = get("vera", "/overview?window=7d");
        assertTrue(part.startsWith("<div id=\"overview\""), part);
        assertTrue(part.contains("hx-get=\"/overview?window=7d\" hx-trigger=\"every 10s\""), part);
        assertTrue(part.contains("Logins, 7 days") && part.contains("Rejected, 7 days"), part);
        assertTrue(get("vera", "/?window=nonsense").contains("/overview?window=hour"));
    }

    @Test
    void aPausedPageDoesNotRefresh() {
        String page = get("vera", "/?window=today&paused=true");
        assertFalse(page.contains("hx-get=\"/overview"), page);
        assertTrue(page.contains("href=\"/?window=today\">Go on"), page);
        assertTrue(page.contains(">paused at "), page);
    }

    @Test
    void serversThatDoNotAnswerAreOneCriticalLineAndNothingIsCalledFine() {
        FakeServerApi.BROKEN.put("GET /virtual-servers", "503 {\"error\":\"starting\"}");
        String page = get("ada", "/");
        assertTrue(page.contains("The RADIUS servers do not answer the console"), page);
        assertTrue(page.contains("1 critical"), page);
        assertFalse(page.contains("all clear"), page);
        assertTrue(page.contains("Not known: the RADIUS servers do not answer."), page);
    }

    @Test
    void aPartThatCannotBeReadIsNamedAsNotChecked() {
        FakeServerApi.BROKEN.put("GET /nas", "503 {\"error\":\"starting\"}");
        String page = get("vera", "/");
        assertTrue(page.contains("Not checked: NAS clients."), page);
        assertTrue(page.contains("Certificate radsec.pem expires"), page);
    }

    @Test
    void withoutADatabaseFiguresAreNotZero() {
        String page = get("vera", "/");
        assertTrue(page.contains("not known without the accounting database"), page);
        assertTrue(page.contains("The console has no accounting database"), page);
    }

    @Test
    void openPagesShareAReading() {
        assertEquals(overview.read(), overview.read());
        Overview.Reading first = overview.read();
        overview.forget();
        assertFalse(first == overview.read());
    }

    @Test
    void itNeedsALogin() {
        given().redirects().follow(false).when().get("/overview").then().statusCode(302);
    }
}
