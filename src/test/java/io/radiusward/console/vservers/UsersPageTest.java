/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Users pages (ADR 0083, the mockups users*.html): the people of the servers' writable SQL store, added, changed,
 * reset, disabled and deleted through their /users API; every change audited, no password ever in a page twice or in
 * the audit log.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class UsersPageTest {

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
    void reset() {
        FakeServerApi.USERS.clear();
        FakeServerApi.USER_WRITES.clear();
    }

    private static void user(String name, String groups, boolean disabled) {
        FakeServerApi.USERS.put(name, new JsonObject().put("name", name).put("fullName", "Jonas Meyer")
                .put("groups", groups).put("password", "nt").put("disabled", disabled).put("replies", "")
                .put("loginTime", "Wk0800-1800").put("version", 1L));
    }

    @Test
    void theListShowsTheStoresUsersAndADrawerToChangeOne() {
        user("j.meyer", "staff, building", false);
        user("intern-2", "staff", true);
        String vera = session("vera");
        String page = get(vera, "/users");
        assertTrue(page.contains("href=\"/users\"") && page.contains(">Users<"), "in the navigation");
        assertTrue(page.contains("<b>2</b>&nbsp;users in store <span class=\"mono\">staff</span>")
                && page.contains("asked by default, harbour"), "the store and who asks it: " + page);
        assertTrue(page.contains(">j.meyer</a><div class=\"muted cert-sub\">Jonas Meyer</div>")
                && page.contains("<span class=\"badge bad\">disabled</span>") && page.contains("password (PEAP, PAP)"),
                "name, full name, how it logs in, status");
        assertFalse(page.contains("+ Add user"), "a viewer adds nobody");

        String drawer = get(vera, "/users?store=staff&selected=j.meyer");
        assertTrue(drawer.contains("value=\"staff, building\"") && drawer.contains("works with PEAP, PAP and TACACS+ (NT"
                + " hash)") && drawer.contains("value=\"Wk0800-1800\"") && drawer.contains("href=\"/audit?object=j.meyer\"")
                && drawer.contains("/vservers/default/login-test?user=j.meyer"), "the drawer: " + drawer);
        assertTrue(drawer.contains("name=\"fullName\" value=\"Jonas Meyer\" maxlength=\"200\" disabled"),
                "read-only for a viewer");
        post(vera).formParam("store", "staff").formParam("version", "1").formParam("fullName", "X")
                .when().post("/users/j.meyer/edit").then().statusCode(403);
        assertTrue(FakeServerApi.USER_WRITES.isEmpty());
    }

    @Test
    void anAdminAddsAUserWhoseGeneratedPasswordIsShownOnceAndNeverAudited() {
        String ada = session("ada");
        assertTrue(get(ada, "/users").contains("href=\"/users/new?store=staff\""));
        String refused = post(ada).formParam("store", "staff").formParam("name", "bad name").formParam("logsInWith",
                "password").formParam("passwordFrom", "typed").formParam("password", "typed-secret-1")
                .when().post("/users/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("letters, digits and . _ @ : + -") && refused.contains("aria-invalid=\"true\""),
                "the server's refusal under its field: " + refused);
        assertFalse(refused.contains("typed-secret-1"), "the password typed is not sent back");

        String shown = post(ada).formParam("store", "staff").formParam("name", "l.holm").formParam("fullName",
                "Lars Holm").formParam("groups", "contractors").formParam("logsInWith", "password")
                .formParam("passwordWorksWith", "peap").formParam("passwordFrom", "generate")
                .formParam("expiration", "2027-03-31").when().post("/users/new").then().statusCode(200).extract().asString();
        assertTrue(shown.contains("value=\"" + FakeServerApi.GENERATED + "\"") && shown.contains("shown once"),
                "the first password, once: " + shown);
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.startsWith("POST /users/staff null ") && sent.contains("\"generatePassword\":\"true\"")
                && sent.contains("\"passwordWorksWith\":\"peap\"") && sent.contains("\"expiration\":\"2027-03-31\""), sent);
        AuditEntry added = audit.recent(20).stream().filter(e -> "l.holm".equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("Users", added.area());
        assertEquals("Added user l.holm to store staff", added.sentence());
        assertEquals("generated, works with PEAP and PAP (NT hash)", added.details().get("password"));
        assertFalse(added.details().toString().contains(FakeServerApi.GENERATED), "never the password");
        assertFalse(get(ada, "/users?store=staff&selected=l.holm").contains(FakeServerApi.GENERATED),
                "not shown again");
    }

    @Test
    void theDrawerSavesWhatChangedAndNothingWhenNothingDid() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Jonas Meyer")
                .formParam("groups", "staff").formParam("loginTime", "Wk0800-1800").formParam("replies", "")
                .when().post("/users/j.meyer/edit").then().statusCode(303)
                .header("Location", containsString("done=unchanged"));
        assertTrue(FakeServerApi.USER_WRITES.isEmpty(), "nothing changed: nothing written");

        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Jonas Meyer")
                .formParam("groups", "staff, building").formParam("loginTime", "Wk0800-1800,Sa0900-1300")
                .formParam("replies", "Framed-IP-Address = 10.21.14.42").when().post("/users/j.meyer/edit").then()
                .statusCode(303).header("Location", containsString("done=saved&name=j.meyer"));
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.startsWith("PUT /users/staff/j.meyer 1 ") && sent.contains("\"groups\":\"staff, building\"")
                && !sent.contains("generatePassword") && !sent.contains("passwordWorksWith"),
                "the password the user has stays: " + sent);
        AuditEntry changed = audit.recent(20).stream().filter(e -> "j.meyer".equals(e.objectId())).findFirst()
                .orElseThrow();
        assertEquals("staff → staff, building", changed.details().get("groups"));
        assertEquals("Wk0800-1800 → Wk0800-1800,Sa0900-1300", changed.details().get("allowed hours"));

        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Late")
                .when().post("/users/j.meyer/edit").then().statusCode(303)
                .header("Location", containsString("problem=Someone+changed+j.meyer"));
    }

    @Test
    void resetDisableAndDeleteAskThePasswordAndDisconnectWhenAsked() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String reset = get(ada, "/users/j.meyer/password?store=staff");
        assertTrue(reset.contains("name=\"confirmPassword\"") && reset.contains("saved it for Wi‑Fi (802.1X) asks again"),
                reset);
        String wrong = post(ada).formParam("store", "staff").formParam("confirmPassword", "nope")
                .when().post("/users/j.meyer/password").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.USER_WRITES.isEmpty(), wrong);
        String renewed = post(ada).formParam("store", "staff").formParam("confirmPassword", "ada")
                .formParam("passwordWorksWith", "pap").when().post("/users/j.meyer/password").then().statusCode(200)
                .extract().asString();
        assertTrue(renewed.contains("value=\"" + FakeServerApi.GENERATED + "\"") && renewed.contains("PAP, TTLS-PAP and"
                + " TACACS+ only (bcrypt)"), renewed);
        assertTrue(FakeServerApi.USER_WRITES.getLast().contains("\"passwordWorksWith\":\"pap\""));

        String disable = get(ada, "/users/j.meyer/disable?store=staff");
        assertTrue(disable.contains("refused from the next login") && disable.contains("name=\"confirmPassword\""),
                disable);
        int writes = FakeServerApi.USER_WRITES.size();
        String refused = post(ada).formParam("store", "staff").formParam("confirmPassword", "nope")
                .formParam("disconnect", "on").when().post("/users/j.meyer/disable").then().statusCode(200).extract()
                .asString();
        assertTrue(refused.contains("That password or code is not right.") && FakeServerApi.USER_WRITES.size() == writes,
                "a wrong password disables nobody");
        int coa = FakeServerApi.COA_CALLS.size();
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").formParam("disconnect", "on")
                .when().post("/users/j.meyer/disable").then().statusCode(303)
                .header("Location", containsString("done=disabled&name=j.meyer"));
        assertTrue(FakeServerApi.USER_WRITES.getLast().contains("\"disabled\":\"true\""));
        assertTrue(FakeServerApi.COA_CALLS.size() > coa && FakeServerApi.COA_CALLS.getLast().contains("user=j.meyer"),
                "its sessions disconnected: " + FakeServerApi.COA_CALLS);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Disabled user j.meyer")
                && e.kind() == AuditEntry.Kind.SECURITY && e.area().equals("Users")));

        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when().post("/users/j.meyer/delete")
                .then().statusCode(303).header("Location", containsString("done=deleted&name=j.meyer"));
        assertTrue(FakeServerApi.USER_WRITES.getLast().startsWith("DELETE /users/staff/j.meyer 3"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted user j.meyer of store staff")
                && e.kind() == AuditEntry.Kind.DELETE));
    }
}
