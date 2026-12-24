/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import io.restassured.specification.RequestSpecification;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The Authorization tab's Edit: usage counters and the rules file of a virtual server with its own settings. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class LimitsFormPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.101." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract().asString();
    }

    private static RequestSpecification post(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.114." + (NEXT.incrementAndGet() % 250 + 1));
    }

    @Test
    void anAdminSetsACounterAndTheRulesFileWithTheirPasswordAgain() {
        long version = FakeServerApi.put("shoal", Map.of("accounting.port", "22401", "auth.port", "22400",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        String ada = session("ada");
        String tab = get(ada, "/vservers/shoal/authz");
        assertTrue(tab.contains("href=\"/vservers/shoal/authz/edit\">Edit counters and rules</a>"), "an Edit button: " + tab);
        assertTrue(tab.matches("(?s).*<dt>Usage counters</dt><dd>[^\n]*· <a href=\"/vservers/shoal/authz/edit\">Edit…</a>.*")
                && tab.contains("<a href=\"/vservers/shoal/authz/edit#rules\">Edit…</a>"),
                "and on the rows themselves, where one looks for them");
        String form = get(ada, "/vservers/shoal/authz/edit");
        assertTrue(form.contains("name=\"counter0.name\"") && form.contains("name=\"rules\"")
                && form.contains("name=\"sqlPassword\""), "a counter row, the rules file, the counters' database");

        Map<String, String> filled = new java.util.HashMap<>(Map.of("version", Long.toString(version),
                "counter0.name", "daily", "counter0.check", "Max-Daily-Session", "counter0.kind", "time",
                "counter0.reset", "daily", "counter0.reply", "Session-Timeout", "counter0.query", ""));
        filled.putAll(Map.of("rules", "/etc/radiusward/rules/shoal.rules", "rulesReload", "", "sqlUrl", "", "sqlUser", ""));
        String ask = post(ada).formParams(filled).formParam("sqlPassword", "").when().post("/vservers/shoal/authz/edit")
                .then().statusCode(200).extract().asString();
        assertTrue(ask.contains("Confirm and save"), "who gets in and for how long: the password again: " + ask);
        post(ada).formParams(filled).formParam("sqlPassword", "").formParam("confirmPassword", "ada").when()
                .post("/vservers/shoal/authz/edit").then().statusCode(303);
        String sent = FakeServerApi.WRITES.getLast();
        assertTrue(sent.startsWith("PUT /virtual-servers/shoal " + version + " ") && sent.contains("\"auth.counters\":\"daily\"")
                && sent.contains("\"auth.counter.daily.check\":\"Max-Daily-Session\"")
                && sent.contains("\"auth.counter.daily.reply\":\"Session-Timeout\"")
                && sent.contains("\"auth.rules\":\"/etc/radiusward/rules/shoal.rules\"")
                && sent.contains("\"auth.stores\":\"staff\""), "its counter and rules, its stores kept: " + sent);
    }

    @Test
    void aWrongRowSaysWhatAndSavesNothing() {
        long version = FakeServerApi.put("sandbar", Map.of("accounting.port", "22411", "auth.stores", "staff",
                "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff"));
        int writes = FakeServerApi.WRITES.size();
        String page = post(session("ada")).formParam("version", Long.toString(version))
                .formParam("counter0.name", "Daily!").formParam("counter0.check", "Max-Daily-Session")
                .formParam("counter0.kind", "time").formParam("counter0.reset", "daily").formParam("counter0.reply", "")
                .formParam("counter0.query", "").formParam("rules", "").formParam("rulesReload", "")
                .formParam("sqlUrl", "").formParam("sqlUser", "").formParam("sqlPassword", "")
                .when().post("/vservers/sandbar/authz/edit").then().statusCode(200).extract().asString();
        assertTrue(page.contains("Not saved: 1 thing to fix below") && page.contains("counter 0, name: a name of lower-case")
                && page.contains("aria-invalid=\"true\""), "the row's field marked: " + page);
        assertTrue(FakeServerApi.WRITES.size() == writes, "nothing sent");
    }

    @Test
    void onlyItsOwnSettingsAndOnlyForAdmins() {
        FakeServerApi.put("lagoon2", Map.of("accounting.port", "22421")); // default's authentication
        String ada = session("ada");
        assertFalse(get(ada, "/vservers/lagoon2/authz").contains("/authz/edit"), "default's: nothing here");
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when().get("/vservers/lagoon2/authz/edit")
                .then().statusCode(303);
        FakeServerApi.put("shoal2", Map.of("accounting.port", "22431", "auth.stores", "staff", "auth.store.staff.type",
                "file", "auth.store.staff.path", "/etc/staff"));
        String vera = session("vera");
        assertFalse(get(vera, "/vservers/shoal2/authz").contains("href=\"/vservers/shoal2/authz/edit\""), "a viewer may not");
        given().cookie(SessionTokens.COOKIE, vera).redirects().follow(false).when().get("/vservers/shoal2/authz/edit")
                .then().statusCode(403);
    }
}
