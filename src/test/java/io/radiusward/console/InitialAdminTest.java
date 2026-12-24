/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.endsWith;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The first admin from console.initial-admin.*: logs in with the file's password and must change it at once. */
@QuarkusTest
@TestProfile(InitialAdminTest.FromSettings.class)
class InitialAdminTest {

    public static class FromSettings implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            try {
                Path secret = Path.of("target", "initial-admin-test", "secret");
                Files.createDirectories(secret.getParent());
                Files.writeString(secret, "the initial secret\n");
                return Map.of("console.memory.operators.ada", "viewer",
                        "console.initial-admin.name", "root",
                        "console.initial-admin.password-file", secret.toString(),
                        "console.data-dir", secret.getParent().toString());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Test
    void theInitialAdminLogsInAndIsSentToChooseItsOwnPassword() {
        given().when().get("/setup").then().statusCode(404);
        TestForms.form().formParam("name", "root").formParam("password", "the initial secret").redirects().follow(false)
                .when().post("/login").then().statusCode(303).header("Location", endsWith("/login/new-password"));
    }
}
