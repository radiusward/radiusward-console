/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.filter.cookie.CookieFilter;
import org.junit.jupiter.api.Test;

@QuarkusTest
class ConsoleTest {

    static CookieFilter logIn(String name) {
        CookieFilter cookies = new CookieFilter();
        TestForms.form().filter(cookies)
                .formParam("name", name)
                .formParam("password", name)
                .redirects()
                .follow(false)
                .when()
                .post("/login")
                .then()
                .statusCode(303)
                .header("Location", endsWith("/"));
        return cookies;
    }

    @Test
    void aStrangerIsSentToTheLoginPage() {
        given().redirects()
                .follow(false)
                .when()
                .get("/")
                .then()
                .statusCode(302)
                .header("Location", endsWith("/login"));
        given().when().get("/login").then().statusCode(200).body(containsString("action=\"/login\""));
    }

    @Test
    void aWrongPasswordIsRefused() {
        TestForms.form().formParam("name", "vera")
                .formParam("password", "wrong")
                .redirects()
                .follow(false)
                .when()
                .post("/login")
                .then()
                .statusCode(303)
                .header("Location", containsString("/login?error=wrong"));
    }

    @Test
    void aPasswordLongerThanBcryptReadsIsRefusedNotCutShort() {
        TestForms.form().formParam("name", "vera")
                .formParam("password", "vera" + "x".repeat(70))
                .redirects()
                .follow(false)
                .when()
                .post("/login")
                .then()
                .statusCode(303)
                .header("Location", containsString("/login?error=wrong"));
    }

    @Test
    void aViewerSeesTheOverviewAndTheAnalyticsModule() {
        CookieFilter cookies = logIn("vera");
        given().filter(cookies)
                .when()
                .get("/")
                .then()
                .statusCode(200)
                .body(containsString("Logged in as vera."))
                .body(containsString("<span>Analytics</span></a>")).body(containsString("<a href=\"/analytics\"><svg class=\"icon\""));
        given().filter(cookies).when().get("/analytics").then().statusCode(200).body(containsString("<h1>Analytics</h1>"));
    }

    @Test
    void anOperatorLogsOutAndIsAStrangerAgain() {
        CookieFilter cookies = logIn("otto");
        given().filter(cookies).when().get("/").then().statusCode(200).body(containsString("otto <span class=\"badge accent\">operator</span>"));
        TestForms.form().filter(cookies)
                .redirects()
                .follow(false)
                .when()
                .post("/logout")
                .then()
                .statusCode(303)
                .header("Location", endsWith("/login"));
        given().filter(cookies)
                .redirects()
                .follow(false)
                .when()
                .get("/")
                .then()
                .statusCode(302)
                .header("Location", endsWith("/login"));
    }

    @Test
    void anAdminHasTheViewerRoleToo() {
        given().filter(logIn("ada")).when().get("/analytics").then().statusCode(200);
    }

    @Test
    void theScriptBundleAndHealthAreServed() {
        given().when().get("/static/bundle/app.js").then().statusCode(200).body(containsString("htmx"));
        given().when().get("/q/health/live").then().statusCode(200);
    }

    @Test
    void theLoginPageOffersHelpWithAForgottenPasswordAndItsStylesOpenToEveryone() {
        given().when().get("/login").then().statusCode(200)
                .body(containsString("href=\"/login/forgot\""))
                .body(containsString("/static/auth.css"));
        given().when().get("/login/forgot").then().statusCode(200).body(containsString("Ask an admin"));
        TestForms.form().formParam("name", "otto").redirects().follow(false).when().post("/login/forgot").then()
                .statusCode(303).header("Location", org.hamcrest.Matchers.endsWith("/login/forgot")); // off by default: nothing sent
        given().when().get("/reset/anything").then().statusCode(200).body(containsString("This link has expired"));
        given().when().get("/static/auth.css").then().statusCode(200).body(containsString("--accent"));
    }

    @Test
    void aRefusedLoginShowsWhyOnThePage() {
        given().when().get("/login?error=wrong").then().statusCode(200).body(containsString("Wrong name or password."));
        given().when().get("/login?error=wait").then().statusCode(200).body(containsString("Wait a minute"));
        given().when().get("/login").then().statusCode(200).body(org.hamcrest.Matchers.not(containsString("role=\"alert\"")));
    }

    @Test
    void signInPagesAskedForByHtmxAreLoadedInFullWithTheirOwnStylesheet() {
        given().header("HX-Request", "true").redirects().follow(false).when().get("/login?changed=1").then()
                .statusCode(200).header("HX-Redirect", "/login?changed=1");
        given().header("HX-Request", "true").redirects().follow(false).when().get("/login/forgot").then()
                .header("HX-Redirect", "/login/forgot");
        given().redirects().follow(false).when().get("/login").then().statusCode(200)
                .body(containsString("/static/auth.css")); // a normal visit is the page itself
        given().header("HX-Request", "true").redirects().follow(false).when().get("/loginx").then()
                .header("HX-Redirect", org.hamcrest.Matchers.nullValue());
    }
}
