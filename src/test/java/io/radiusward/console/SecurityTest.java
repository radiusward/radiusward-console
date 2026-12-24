/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

/** The protections Quarkus gives the console: CSRF tokens, no Basic auth, closed by default, security headers. */
@QuarkusTest
class SecurityTest {

    @Test
    void aFormPostWithoutItsCsrfTokenIsRefused() {
        given().formParam("name", "vera").formParam("password", "vera").redirects().follow(false)
                .when().post("/login").then().statusCode(400);
        given().cookie("csrf-token", TestForms.TOKEN).formParam("csrf-token", "another").formParam("name", "vera")
                .formParam("password", "vera").redirects().follow(false).when().post("/login").then().statusCode(400);
    }

    @Test
    void theLoginPageCarriesTheCsrfToken() {
        given().when().get("/login").then().statusCode(200)
                .body(containsString("name=\"csrf-token\""))
                .cookie("csrf-token", notNullValue());
    }

    @Test
    void basicAuthNeverLogsAnyoneIn() {
        given().auth().preemptive().basic("vera", "vera").redirects().follow(false).when().get("/")
                .then().statusCode(302).header("Location", endsWith("/login"));
    }

    @Test
    void anEndpointWithoutASecurityAnnotationStaysShut() {
        given().redirects().follow(false).when().get("/forgotten-annotation")
                .then().statusCode(not(200)).body(not(containsString("should never be seen")));
        given().filter(ConsoleTest.logIn("ada")).when().get("/forgotten-annotation")
                .then().statusCode(403).body(not(containsString("should never be seen")));
    }

    @Test
    void everyResponseCarriesTheSecurityHeaders() {
        given().when().get("/login").then()
                .header("Content-Security-Policy", containsString("frame-ancestors 'none'"))
                .header("X-Frame-Options", "DENY")
                .header("X-Content-Type-Options", "nosniff")
                .header("Referrer-Policy", "same-origin")
                .header("Strict-Transport-Security", containsString("max-age="));
    }
}
