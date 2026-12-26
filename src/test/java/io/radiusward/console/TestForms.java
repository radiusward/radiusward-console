/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;

import io.radiusward.console.session.SessionTokens;
import io.restassured.specification.RequestSpecification;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Requests as a browser makes them: a sign-in, a page, and form posts with the CSRF token in the cookie and in the form
 * (quarkus-rest-csrf).
 */
public final class TestForms {

    static final String TOKEN = "MDEyMzQ1Njc4OWFiY2RlZg";

    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    private TestForms() {}

    public static RequestSpecification form() {
        return given().cookie("csrf-token", TOKEN).formParam("csrf-token", TOKEN);
    }

    /** Signs {@code name} in, whose password in the tests is the name itself; the session's cookie. */
    public static String session(String name) {
        return form().header("X-Forwarded-For", address()).formParam("name", name).formParam("password", name)
                .redirects().follow(false).when().post("/login").getCookie(SessionTokens.COOKIE);
    }

    /** The page at {@code path}, which must answer 200. */
    public static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract()
                .asString();
    }

    /** A form post to fill in and send; a redirect is not followed. */
    public static RequestSpecification post(String session) {
        return form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", address());
    }

    /** Another address each time: wrong passwords from one address make it wait. */
    private static String address() {
        int n = ADDRESSES.incrementAndGet();
        return "198.19." + n / 250 % 250 + "." + (n % 250 + 1);
    }
}
