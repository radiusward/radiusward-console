/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The first login with a temporary password: nothing opens until the operator has chosen their own. */
@QuarkusTest
class FirstLoginTest {

    static final String TEMPORARY = "Abcd-efgh-jkmn-pqrs";

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    AuditLog audit;

    private String logInAs(String name) {
        ((MemoryConsoleUsers) ClientProxy.unwrap(users)).create(new NewOperator(name, "", "operator",
                hashes.rehash(TEMPORARY), true, Instant.now().plus(Duration.ofDays(7)), "test"), Instant.now());
        var response = TestForms.form().header("X-Forwarded-For", "192.0.2.60")
                .formParam("name", name)
                .formParam("password", TEMPORARY)
                .redirects()
                .follow(false)
                .when()
                .post("/login");
        response.then().statusCode(303).header("Location", endsWith("/login/new-password"));
        return response.getCookie(SessionTokens.COOKIE);
    }

    @Test
    void everyPageLeadsToTheNewPasswordPageUntilOneIsChosen() {
        String token = logInAs("kim");
        given().cookie(SessionTokens.COOKIE, token).redirects().follow(false).when().get("/")
                .then().statusCode(303).header("Location", endsWith("/login/new-password"));
        given().cookie(SessionTokens.COOKIE, token).redirects().follow(false).when().get("/analytics")
                .then().statusCode(303).header("Location", endsWith("/login/new-password"));
        given().cookie(SessionTokens.COOKIE, token).header("HX-Request", "true").when().get("/analytics")
                .then().header("HX-Redirect", "/login/new-password");
        given().cookie(SessionTokens.COOKIE, token).when().get("/login/new-password")
                .then().statusCode(200).body(containsString("temporary password"));
    }

    @Test
    void theNewPasswordFollowsTheRulesAndDiffersFromTheTemporaryOne() {
        String token = logInAs("lou");
        save(token, "a long new password", "another long password").then().statusCode(400).body(containsString("differ"));
        save(token, "short", "short").then().statusCode(400).body(containsString("12 characters"));
        save(token, TEMPORARY, TEMPORARY).then().statusCode(400).body(containsString("different from the temporary"));
    }

    @Test
    void savingStartsAFullSessionAndTheHalfFinishedOneEnds() {
        String token = logInAs("max");
        var saved = save(token, "my own long password", "my own long password");
        saved.then().statusCode(303).header("Location", endsWith("/"));
        String fresh = saved.getCookie(SessionTokens.COOKIE);
        given().cookie(SessionTokens.COOKIE, fresh).when().get("/").then().statusCode(200).body(containsString("max <span class=\"badge accent\">operator</span>"));
        given().cookie(SessionTokens.COOKIE, token).redirects().follow(false).when().get("/")
                .then().statusCode(302).header("Location", endsWith("/login"));
        assertFalse(users.find("max").orElseThrow().passwordTemporary());
        assertEquals("Replaced the temporary password", audit.recent(10).stream()
                .filter(e -> "max".equals(e.objectId())).findFirst().orElseThrow().sentence());
        TestForms.form().formParam("name", "max").formParam("password", "my own long password").redirects().follow(false)
                .when().post("/login").then().statusCode(303).header("Location", endsWith("/"));
    }

    @Test
    void aFullSessionDoesNotOpenTheNewPasswordPage() {
        given().filter(ConsoleTest.logIn("vera")).redirects().follow(false).when().get("/login/new-password")
                .then().statusCode(403);
    }

    private static io.restassured.response.Response save(String token, String password, String again) {
        return TestForms.form().cookie(SessionTokens.COOKIE, token)
                .formParam("password", password)
                .formParam("again", again)
                .redirects()
                .follow(false)
                .when()
                .post("/login/new-password");
    }
}
