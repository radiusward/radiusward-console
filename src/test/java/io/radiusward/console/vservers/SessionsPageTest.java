/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.session.SessionTokens;
import org.junit.jupiter.api.Test;

/**
 * Active sessions (the mockup sessions.html) without the accounting database: in the menu, it says where sessions come
 * from; ending one is for operators, and a session that is not there sends you back saying so.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SessionsPageTest {

    @Test
    void aViewerFindsItInTheMenuAndIsToldWhereSessionsComeFrom() {
        String viewer = session("vera");
        String page = given().cookie(SessionTokens.COOKIE, viewer).when().get("/sessions").then().statusCode(200)
                .extract().asString();
        assertTrue(page.contains("href=\"/sessions\"") && page.contains("Active sessions"), "in the navigation");
        assertTrue(page.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>"), page);
        assertTrue(!page.contains("Export CSV"), "nothing to export");
        assertEquals(503, given().cookie(SessionTokens.COOKIE, viewer).when().get("/sessions/export").then().extract()
                .statusCode());
        assertEquals(403, given().cookie(SessionTokens.COOKIE, viewer).redirects().follow(false).when()
                .get("/sessions/00000000-0000-0000-0000-000000000001/disconnect").then().extract().statusCode(),
                "a viewer ends no session");
        assertEquals(403, given().cookie(SessionTokens.COOKIE, viewer).redirects().follow(false).when()
                .get("/sessions/00000000-0000-0000-0000-000000000001/change").then().extract().statusCode(),
                "nor changes one");
        assertEquals(403, given().cookie(SessionTokens.COOKIE, viewer).redirects().follow(false).when()
                .get("/sessions/bulk?vs=harbour&action=disconnect").then().extract().statusCode(),
                "nor acts on many");
        given().redirects().follow(false).when().get("/sessions").then().statusCode(302);
    }

    @Test
    void endingASessionThatIsNotThereSendsYouBackSayingSo() {
        String location = given().cookie(SessionTokens.COOKIE, session("otto")).redirects().follow(false).when()
                .get("/sessions/not-a-session/disconnect").then().statusCode(303).extract().header("Location");
        assertTrue(location.contains("/sessions?selected=not-a-session&problem=That+session+has+ended"), location);
        String change = given().cookie(SessionTokens.COOKIE, session("otto")).redirects().follow(false).when()
                .get("/sessions/not-a-session/change").then().statusCode(303).extract().header("Location");
        assertTrue(change.contains("problem=That+session+has+ended"), change);
        String otto = session("otto");
        String noFilter = given().cookie(SessionTokens.COOKIE, otto).redirects().follow(false).when()
                .get("/sessions/bulk?action=disconnect").then().statusCode(303).extract().header("Location");
        assertTrue(noFilter.contains("problem=Choose+a+filter+first"), "never every session at once: " + noFilter);
        String list = given().cookie(SessionTokens.COOKIE, otto).when().get("/sessions").then().statusCode(200).extract()
                .asString();
        assertTrue(!list.contains("Disconnect all"), "no sessions to read: no bulk bar either");
        String bulkPage = given().cookie(SessionTokens.COOKIE, otto).when().get("/sessions/bulk?vs=harbour&action=change")
                .then().statusCode(200).extract().asString();
        assertTrue(bulkPage.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>"), bulkPage);
        String unknownRun = given().cookie(SessionTokens.COOKIE, otto).redirects().follow(false).when()
                .get("/sessions/bulk/nope").then().statusCode(303).extract().header("Location");
        assertTrue(unknownRun.contains("problem=No+such+bulk+action"), unknownRun);
    }
}
