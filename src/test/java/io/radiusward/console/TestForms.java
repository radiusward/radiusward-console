/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;

import io.restassured.specification.RequestSpecification;

/** Form posts as a browser makes them: the CSRF token in its cookie and in the form (quarkus-rest-csrf). */
public final class TestForms {

    static final String TOKEN = "MDEyMzQ1Njc4OWFiY2RlZg";

    private TestForms() {}

    public static RequestSpecification form() {
        return given().cookie("csrf-token", TOKEN).formParam("csrf-token", TOKEN);
    }
}
