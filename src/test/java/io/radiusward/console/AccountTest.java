/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** My account: every operator's own password, full name and sessions. Each test makes its own operator. */
@QuarkusTest
class AccountTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    AuditLog audit;

    private String operator(String role) {
        String name = "me" + NEXT.incrementAndGet();
        ((MemoryConsoleUsers) ClientProxy.unwrap(users))
                .create(new NewOperator(name, "", role, hashes.rehash(name + "-password"), false, null, "test"), Instant.now());
        return name;
    }

    private static String session(String name, String password) {
        return TestForms.form().header("X-Forwarded-For", "192.0.2." + (NEXT.incrementAndGet() % 250 + 1))
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) Firefox/133.0")
                .formParam("name", name).formParam("password", password)
                .redirects().follow(false).when().post("/login").getCookie(SessionTokens.COOKIE);
    }

    private static Response post(String session, String path, String... params) {
        var spec = TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false);
        for (int i = 0; i < params.length; i += 2) {
            spec = spec.formParam(params[i], params[i + 1]);
        }
        return spec.when().post(path);
    }

    private static boolean works(String session) {
        return given().cookie(SessionTokens.COOKIE, session).redirects().follow(false).when().get("/").statusCode() == 200;
    }

    private String lastAbout(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).findFirst().map(AuditEntry::sentence).orElse("");
    }

    @Test
    void everyRoleHasMyAccountAndTheTopBarLinksThere() {
        String me = operator("viewer");
        String s = session(me, me + "-password");
        given().cookie(SessionTokens.COOKIE, s).when().get("/account").then().statusCode(200)
                .body(containsString("<h1>My account</h1>")).body(containsString("This session"));
        given().cookie(SessionTokens.COOKIE, s).when().get("/").then().body(containsString("href=\"/account\""));
    }

    @Test
    void changingThePasswordEndsTheOtherSessionsAndKeepsThisOne() {
        String me = operator("operator");
        String laptop = session(me, me + "-password");
        String phone = session(me, me + "-password");
        post(laptop, "/account/password", "current", me + "-password", "password", "a brand new password", "again",
                "a brand new password").then().statusCode(303).header("Location", endsWith("/account?done=password"));
        assertTrue(works(laptop), "this session stays");
        assertTrue(!works(phone), "the other one ended");
        assertTrue(PasswordHashes.matches("a brand new password", users.find(me).orElseThrow().passwordHash()));
        assertEquals("Changed their own password (1 other session ended)", lastAbout(me));
        assertTrue(session(me, "a brand new password") != null);
    }

    @Test
    void aWrongCurrentPasswordIsRefusedAndCountedAndTheRulesHold() {
        String me = operator("viewer");
        String s = session(me, me + "-password");
        post(s, "/account/password", "current", "wrong", "password", "a brand new password", "again", "a brand new password")
                .then().statusCode(200).body(containsString("current password is not right"));
        assertEquals(1, users.find(me).orElseThrow().failedLogins(), "counted like a login");
        assertEquals("Wrong current password when changing the password (1st try)", lastAbout(me));
        post(s, "/account/password", "current", me + "-password", "password", "short", "again", "short")
                .then().body(containsString("12 characters"));
        post(s, "/account/password", "current", me + "-password", "password", "a brand new password", "again", "something else")
                .then().body(containsString("differ"));
        post(s, "/account/password", "current", me + "-password", "password", me + "-password", "again", me + "-password")
                .then().body(containsString("different from the current"));
        assertTrue(PasswordHashes.matches(me + "-password", users.find(me).orElseThrow().passwordHash()), "unchanged");
    }

    @Test
    void theFullNameIsSaved() {
        String me = operator("viewer");
        String s = session(me, me + "-password");
        post(s, "/account/name", "fullName", "  Kim Lee  ").then().statusCode(303);
        assertEquals("Kim Lee", users.find(me).orElseThrow().fullName());
        assertEquals("Changed their own full name to \"Kim Lee\"", lastAbout(me));
    }

    @Test
    void sessionsEndOneByOneOrAllOthersButNeverSomeoneElses() {
        String me = operator("operator");
        String other = operator("operator");
        String mine = session(me, me + "-password");
        String second = session(me, me + "-password");
        String third = session(me, me + "-password");
        String theirs = session(other, other + "-password");

        String page = given().cookie(SessionTokens.COOKIE, mine).when().get("/account").asString();
        Matcher ends = Pattern.compile("/account/sessions/([0-9a-f]{16})/end").matcher(page);
        assertTrue(ends.find(), page);
        post(mine, "/account/sessions/" + ends.group(1) + "/end").then().statusCode(303);
        assertEquals(1, (works(second) ? 1 : 0) + (works(third) ? 1 : 0), "one of the other two ended");

        String theirId = io.radiusward.console.session.SessionStore.handle(SessionTokens.hash(theirs));
        post(mine, "/account/sessions/" + theirId + "/end").then().statusCode(200).body(containsString("not one you can end"));
        assertTrue(works(theirs), "someone else's session is untouched");

        post(mine, "/account/sessions/end-others").then().statusCode(303);
        assertTrue(works(mine));
        assertTrue(!works(second) && !works(third));
        given().cookie(SessionTokens.COOKIE, mine).when().get("/account").then()
                .body(not(containsString("Log out other sessions")));
    }

    @Test
    void theCurrentSessionIsNotEndedFromTheList() {
        String me = operator("viewer");
        String s = session(me, me + "-password");
        String id = io.radiusward.console.session.SessionStore.handle(SessionTokens.hash(s));
        post(s, "/account/sessions/" + id + "/end").then().statusCode(200).body(containsString("not one you can end"));
        assertTrue(works(s));
    }

    @Test
    void aLoginThatMustStillChangeItsPasswordCannotOpenMyAccount() {
        String name = "tmp" + NEXT.incrementAndGet();
        ((MemoryConsoleUsers) ClientProxy.unwrap(users)).create(new NewOperator(name, "", "viewer",
                hashes.rehash("Temp-pass-1234"), true, Instant.now().plus(Duration.ofDays(7)), "test"), Instant.now());
        String s = session(name, "Temp-pass-1234");
        given().cookie(SessionTokens.COOKIE, s).redirects().follow(false).when().get("/account")
                .then().statusCode(303).header("Location", endsWith("/login/new-password"));
    }

    @Test
    void myAccountShowsTheAddressAnAdminSetButDoesNotEditIt() {
        String me = operator("viewer");
        String s = session(me, me + "-password");
        given().cookie(SessionTokens.COOKIE, s).when().get("/account").then()
                .body(containsString("<dt>E-mail</dt><dd><span class=\"muted\">none</span>"))
                .body(containsString("set by an admin"))
                .body(not(containsString("name=\"email\"")))
                .body(not(containsString("reset through it"))); // reset by e-mail is off in this profile
        users.setEmail(me, me + "@example.org");
        given().cookie(SessionTokens.COOKIE, s).when().get("/account").then()
                .body(containsString("<dt>E-mail</dt><dd>" + me + "@example.org"));
    }
}
