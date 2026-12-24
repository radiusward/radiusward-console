/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** No admin and no initial-admin settings: the console offers /setup with the token from its data directory. */
@QuarkusTest
@TestProfile(SetupModeTest.NoAdmin.class)
class SetupModeTest {

    static final Path DATA = Path.of("target", "setup-mode-test");

    public static class NoAdmin implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("console.memory.operators.ada", "viewer", "console.data-dir", DATA.toString());
        }
    }

    @Test
    void theFirstAdminIsCreatedWithTheTokenAndSetupIsGoneAfterwards() throws Exception {
        given().redirects().follow(false).when().get("/login").then().statusCode(303).header("Location", endsWith("/setup"));
        given().when().get("/setup").then().statusCode(200).body(containsString("setup-token"));
        String token = Files.readString(DATA.resolve("setup-token")).strip();

        TestForms.form().formParam("token", "wrong").formParam("name", "root").formParam("password", "a long password")
                .formParam("again", "a long password").when().post("/setup")
                .then().statusCode(400).body(containsString("does not work"));

        TestForms.form().formParam("token", token).formParam("name", "root").formParam("fullName", "First Admin")
                .formParam("password", "a long password").formParam("again", "a long password")
                .redirects().follow(false).when().post("/setup")
                .then().statusCode(303).header("Location", endsWith("/login?setup=done"));

        assertFalse(Files.exists(DATA.resolve("setup-token")));
        given().when().get("/setup").then().statusCode(404);
        given().when().get("/login?setup=done").then().statusCode(200).body(containsString("first admin is ready"));
        TestForms.form().formParam("name", "root").formParam("password", "a long password").redirects().follow(false)
                .when().post("/login").then().statusCode(303).header("Location", endsWith("/"));
    }
}
