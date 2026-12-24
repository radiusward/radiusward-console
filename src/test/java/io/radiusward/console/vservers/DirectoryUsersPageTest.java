/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Users of a directory (ADR 0083): read-only, found by name; blocked here through the store asked before it. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class DirectoryUsersPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    AuditLog audit;

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract().asString();
    }

    private static io.restassured.specification.RequestSpecification post(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1));
    }

    @BeforeEach
    void on() {
        FakeServerApi.WITH_DIRECTORY.set(true);
        FakeServerApi.USERS.clear();
        FakeServerApi.USER_WRITES.clear();
    }

    @AfterEach
    void off() {
        FakeServerApi.WITH_DIRECTORY.set(false);
    }

    @Test
    void aDirectorysPeopleAreShownReadOnlyAndBlockedHere() {
        String vera = session("vera");
        assertTrue(get(vera, "/users").contains("ad · directory, read-only"), "the store choice names the directory");
        String page = get(vera, "/users?store=ad");
        assertTrue(page.contains(">c.dupont</a><div class=\"muted cert-sub\">Claire Dupont</div>")
                && page.contains("<span class=\"badge bad\">disabled in the directory</span>")
                && page.contains("read-only here"), page);
        assertFalse(page.contains("+ Add user"), "nobody is added to a directory here");
        String drawer = get(vera, "/users?store=ad&selected=c.dupont");
        assertTrue(drawer.contains("c.dupont@example.org") && drawer.contains("CN=Claire Dupont,OU=Staff")
                && drawer.contains("Staff, VPN Users") && !drawer.contains("Block here…"), "a viewer blocks nobody");

        String ada = session("ada");
        assertTrue(get(ada, "/users?store=ad&selected=c.dupont").contains("href=\"/users/c.dupont/block?store=ad\""));
        String sure = get(ada, "/users/c.dupont/block?store=ad");
        assertTrue(sure.contains("an entry refusing them goes into store <span class=\"mono\">staff</span>")
                && sure.contains("the directory is not changed"), sure);
        String wrong = post(ada).formParam("store", "ad").formParam("confirmPassword", "nope").when()
                .post("/users/c.dupont/block").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.USER_WRITES.isEmpty());
        post(ada).formParam("store", "ad").formParam("confirmPassword", "ada").when().post("/users/c.dupont/block")
                .then().statusCode(303).header("Location", containsString("done=blocked&name=c.dupont"));
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.startsWith("POST /users/staff null ") && sent.contains("\"name\":\"c.dupont\"")
                && sent.contains("\"disabled\":\"true\"") && sent.contains("\"logsInWith\":\"certificate\"")
                && !sent.contains("generatePassword"), "a refusing entry without a password: " + sent);
        assertTrue(get(ada, "/users?store=ad").contains("<span class=\"badge bad\">blocked here</span>"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.kind() == AuditEntry.Kind.SECURITY
                && e.sentence().startsWith("Blocked ad user c.dupont here")));

        post(ada).formParam("store", "ad").formParam("confirmPassword", "ada").when().post("/users/c.dupont/unblock")
                .then().statusCode(303).header("Location", containsString("done=unblocked"));
        assertTrue(FakeServerApi.USER_WRITES.getLast().startsWith("DELETE /users/staff/c.dupont 1"));
        assertFalse(FakeServerApi.USERS.containsKey("c.dupont"));
    }
}
