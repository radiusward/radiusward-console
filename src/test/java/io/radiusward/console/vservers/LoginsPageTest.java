/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The Login log page (the mockup logins.html) without the accounting database: it says how to give it one. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class LoginsPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.102." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    @Test
    void aViewerFindsItInTheMenuAndIsToldWhereLoginsComeFrom() {
        String page = given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/logins").then().statusCode(200)
                .extract().asString();
        assertTrue(page.contains("href=\"/logins\"") && page.contains("Login log"), "in the navigation");
        assertTrue(page.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>")
                && page.contains("<span class=\"mono\">auth.log.sql.url</span>"), "where logins come from: " + page);
    }

    @Test
    void aLoginTestIsFilledInFromALogin() {
        String form = given().cookie(SessionTokens.COOKIE, session("ada")).when()
                .get("/vservers/harbour/login-test?user=j.meyer&nas=harbour-nas&calling=3C-22-FB-91-0E-4A").then()
                .statusCode(200).extract().asString();
        assertTrue(form.contains("value=\"j.meyer\"") && form.contains("3C-22-FB-91-0E-4A"), "filled in: " + form);
    }
}
