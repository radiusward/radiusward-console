/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Signing in through the running console; addresses come from X-Forwarded-For (127.0.0.1 is a trusted proxy in tests). */
@QuarkusTest
class SignInTest {

    @Inject
    AuditLog audit;

    @Inject
    ConsoleUsers users;

    /** The in-memory store behind Quarkus' proxy, for what the Operators screen will do later (disable). */
    private MemoryConsoleUsers memory() {
        return (MemoryConsoleUsers) ClientProxy.unwrap(users);
    }

    private static Response logIn(String name, String password, String from) {
        return TestForms.form().header("X-Forwarded-For", from)
                .formParam("name", name)
                .formParam("password", password)
                .redirects()
                .follow(false)
                .when()
                .post("/login");
    }

    private List<String> sentencesAbout(String name) {
        return audit.recent(1000).stream()
                .filter(e -> name.equals(e.objectId()))
                .map(AuditEntry::sentence)
                .toList()
                .reversed();
    }

    @Test
    void fiveWrongPasswordsFromFiveAddressesLockLenaWithTheSameAnswer() {
        for (int i = 1; i <= 5; i++) {
            logIn("lena", "wrong", "198.51.100." + i).then().statusCode(303).header("Location", endsWith("/login?error=wrong"));
        }
        logIn("lena", "lena", "198.51.100.9").then().statusCode(303).header("Location", endsWith("/login?error=wrong"));
        List<String> said = sentencesAbout("lena");
        assertEquals("Wrong password for lena (5th try; locked for 15 min)", said.get(4));
        assertEquals("Refused a login of lena: locked for 15 more min", said.get(5));
        AuditEntry locked = audit.recent(1000).stream().filter(e -> "lena".equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("198.51.100.9", locked.actorAddress(), "the forwarded address, not the proxy's");
    }

    @Test
    void anAddressWithThreeWrongPasswordsIsAskedToWait() {
        String from = "203.0.113.77";
        for (String name : List.of("vera", "otto", "nobody")) {
            logIn(name, "wrong", from).then().header("Location", endsWith("/login?error=wrong"));
        }
        logIn("vera", "vera", from).then().statusCode(303).header("Location", endsWith("/login?error=wait"));
        given().when().get("/login?error=wait").then().statusCode(200).body(containsString("Wait a minute"));
    }

    @Test
    void disablingDirkEndsHisOpenSession() {
        String token = logIn("dirk", "dirk", "192.0.2.40").getCookie(SessionTokens.COOKIE);
        given().cookie(SessionTokens.COOKIE, token).when().get("/").then().statusCode(200);
        memory().setStatus("dirk", Account.Status.DISABLED);
        try {
            given().cookie(SessionTokens.COOKIE, token)
                    .redirects()
                    .follow(false)
                    .when()
                    .get("/")
                    .then()
                    .statusCode(302)
                    .header("Location", endsWith("/login"));
            logIn("dirk", "dirk", "192.0.2.41").then().header("Location", endsWith("/login?error=wrong"));
            assertEquals("Refused a login of dirk: the account is disabled", sentencesAbout("dirk").getLast());
        } finally {
            memory().setStatus("dirk", Account.Status.ACTIVE);
        }
    }

    @Test
    void loggingInAndOutIsRecordedWithTheBrowser() {
        String token = TestForms.form().header("X-Forwarded-For", "192.0.2.50")
                .header("User-Agent", "Firefox/133 test")
                .formParam("name", "ada")
                .formParam("password", "ada")
                .redirects()
                .follow(false)
                .when()
                .post("/login")
                .getCookie(SessionTokens.COOKIE);
        TestForms.form().header("X-Forwarded-For", "192.0.2.50")
                .cookie(SessionTokens.COOKIE, token)
                .redirects()
                .follow(false)
                .when()
                .post("/logout")
                .then()
                .statusCode(303);
        List<AuditEntry> ada = audit.recent(1000).stream().filter(e -> "ada".equals(e.objectId())).toList();
        assertEquals("Logged out", ada.get(0).sentence());
        assertEquals("Logged in", ada.get(1).sentence());
        assertEquals("Firefox/133 test", ada.get(1).details().get("browser"));
        assertEquals("192.0.2.50", ada.get(0).actorAddress());
    }
}
