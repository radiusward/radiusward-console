/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.session.ReturnTo;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;

/** Signing in opens the page asked for before it, once, and only a page of the console's own. */
@QuarkusTest
class ReturnToFlowTest {

    private static String signIn(String asked) {
        Response login = TestForms.form().header("X-Forwarded-For", "198.51.100.211")
                .cookie(ReturnTo.COOKIE, asked)
                .formParam("name", "vera").formParam("password", "vera")
                .redirects().follow(false).when().post("/login");
        assertEquals(303, login.statusCode());
        return login.getCookie(SessionTokens.COOKIE);
    }

    @Test
    void thePageAskedForIsOpenedOnceSignedIn() {
        Response asked = given().redirects().follow(false).when().get("/vservers?x=1");
        assertEquals(302, asked.statusCode());
        String kept = asked.getCookie(ReturnTo.COOKIE);
        assertEquals("%2Fvservers%3Fx%3D1", kept, "kept while signing in");
        assertTrue(asked.getHeader("Set-Cookie").contains("HttpOnly"));

        String session = signIn(kept);
        Response home = given().cookie(SessionTokens.COOKIE, session).cookie(ReturnTo.COOKIE, kept)
                .redirects().follow(false).when().get("/");
        assertEquals(303, home.statusCode());
        assertTrue(home.getHeader("Location").endsWith("/vservers?x=1"), home.getHeader("Location"));
        assertEquals("", home.getCookie(ReturnTo.COOKIE), "cleared: opened once");
    }

    @Test
    void anotherSiteOrASignInPageIsNeverOpened() {
        Response fragment = given().header("HX-Request", "true").redirects().follow(false).when().get("/vservers/table");
        assertNull(fragment.getCookie(ReturnTo.COOKIE), "a fragment is no page to come back to");
        String session = signIn("x");
        for (String bad : new String[] {"%2F%2Fevil.example%2F", "https%3A%2F%2Fevil.example", "%2Flogin"}) {
            Response home = given().cookie(SessionTokens.COOKIE, session).cookie(ReturnTo.COOKIE, bad)
                    .redirects().follow(false).when().get("/");
            assertEquals(200, home.statusCode(), bad);
            assertEquals("", home.getCookie(ReturnTo.COOKIE), "cleared all the same");
        }
    }
}
