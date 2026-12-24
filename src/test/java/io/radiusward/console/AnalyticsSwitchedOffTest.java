/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.restassured.filter.cookie.CookieFilter;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The same console build with analytics switched off by configuration. */
@QuarkusTest
@TestProfile(AnalyticsSwitchedOffTest.Off.class)
class AnalyticsSwitchedOffTest {

    public static class Off implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("console.modules.analytics.enabled", "false");
        }
    }

    @Test
    void itsEntryIsGoneAndItsPagesAreNotFound() {
        CookieFilter cookies = ConsoleTest.logIn("ada");
        given().filter(cookies)
                .when()
                .get("/")
                .then()
                .statusCode(200)
                .body(containsString("Logged in as ada."))
                .body(not(containsString("/analytics")));
        given().filter(cookies).when().get("/analytics").then().statusCode(404);
        given().when().get("/analytics").then().statusCode(404);
    }
}
