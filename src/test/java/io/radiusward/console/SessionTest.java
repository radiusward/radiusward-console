/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import io.restassured.http.Cookie;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

@QuarkusTest
class SessionTest {

    @Inject
    SessionStore sessions;

    private static Response logIn(String name) {
        return TestForms.form().formParam("name", name)
                .formParam("password", name)
                .redirects()
                .follow(false)
                .when()
                .post("/login");
    }

    private static void refused(String token) {
        given().cookie(SessionTokens.COOKIE, token)
                .redirects()
                .follow(false)
                .when()
                .get("/")
                .then()
                .statusCode(302)
                .header("Location", endsWith("/login"));
    }

    @Test
    void theCookieIsARandomTokenTheBrowserKeepsToItself() {
        Response r = logIn("vera");
        r.then().statusCode(303);
        Cookie c = r.getDetailedCookie(SessionTokens.COOKIE);
        assertTrue(c.isHttpOnly());
        assertEquals("Lax", c.getSameSite());
        assertTrue(c.getValue().length() >= 40 && !c.getValue().contains("vera"), c.getValue());
    }

    @Test
    void aCopyOfTheCookieTakenBeforeLogoutIsRefusedAfterIt() {
        String copy = logIn("otto").getCookie(SessionTokens.COOKIE);
        given().cookie(SessionTokens.COOKIE, copy).when().get("/").then().statusCode(200);

        TestForms.form().cookie(SessionTokens.COOKIE, copy)
                .redirects()
                .follow(false)
                .when()
                .post("/logout")
                .then()
                .statusCode(303)
                .cookie(SessionTokens.COOKIE, io.restassured.matcher.RestAssuredMatchers.detailedCookie().maxAge(0));

        refused(copy);
    }

    @Test
    void logOutEverywhereEndsEverySessionOfTheOperator() {
        String laptop = logIn("ada").getCookie(SessionTokens.COOKIE);
        String phone = logIn("ada").getCookie(SessionTokens.COOKIE);
        sessions.deleteAllOf("ada");
        refused(laptop);
        refused(phone);
    }

    @Test
    void aMadeUpTokenIsAStrangerAndTheLoginPageStillOpens() {
        refused(SessionTokens.newToken());
        given().cookie(SessionTokens.COOKIE, "not-a-session").when().get("/login").then().statusCode(200);
    }

    @Test
    void anHtmxRequestWithoutASessionIsToldWhereToGo() {
        given().header("HX-Request", "true")
                .redirects()
                .follow(false)
                .when()
                .get("/analytics")
                .then()
                .statusCode(401)
                .header("HX-Redirect", "/login");
    }
}
