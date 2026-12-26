/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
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

    @Inject
    AuditLog audit;

    @BeforeEach
    void reset() {
        FakeUsers.USERS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.GROUPS.clear();
    }

    @Test
    void theQuickFiltersCountAndHoldOnPagesOfTheirOwn() {
        for (int i = 0; i < 60; i++) {
            user("off-%02d".formatted(i), "staff", true);
        }
        user("on", "staff", false);
        user("soon", "staff", false);
        FakeUsers.USERS.get("soon").put("expiration", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(3)
                .toString());
        String vera = session("vera");
        String page = get(vera, "/users?show=disabled");
        assertTrue(page.contains(">Disabled 60</a>") && page.contains(">Expires soon 1</a>")
                && page.contains("50 of 60") && page.contains("&amp;show=disabled&amp;after=off-49\""), page);
        assertFalse(page.contains(">on</a>") || page.contains("Never logged in"), "no log here: nobody is said never to");
        String next = get(vera, "/users?show=disabled&after=off-49");
        assertTrue(next.contains(">off-50</a>") && !next.contains(">off-49</a>") && next.contains("10 of 60"), next);
        assertTrue(get(vera, "/users?q=nobody").contains("No user matches. <a href=\"/users?store=staff\">Show them all</a>"));
    }

    @Test
    void addingShowsWhatTheUserWillGetWithoutWritingAnything() {
        FakeUsers.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120").put("version", 1L));
        String ada = session("ada");
        String form = get(ada, "/users/new");
        assertTrue(form.contains("What you will get") && form.contains(">Works with</p>")
                && form.contains(">Where it comes from</p>") && form.contains("class=\"save-bar\""), form);
        String preview = post(ada).formParam("store", "staff").formParam("name", "l.holm").formParam("groups", "staff, nope")
                .formParam("passwordFrom", "generate").formParam("expiration", "2027-03-31").when().post("/users/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(preview.contains("l.holm") && preview.contains("VLAN 120") && preview.contains("31 Mar 2027")
                && preview.contains("generated and shown once") && preview.contains("no settings in this store"), preview);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(session("vera")).formParam("store", "staff").when().post("/users/preview").then().statusCode(403);
    }

    private static void user(String name, String groups, boolean disabled) {
        FakeUsers.USERS.put(name, new JsonObject().put("name", name).put("fullName", "Jonas Meyer")
                .put("groups", groups).put("password", "nt").put("disabled", disabled).put("replies", "")
                .put("loginTime", "Wk0800-1800").put("version", 1L));
    }

    @Test
    void theListShowsTheStoresUsersAndADrawerToChangeOne() {
        user("j.meyer", "staff, building", false);
        user("intern-2", "staff", true);
        FakeUsers.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120").put("version", 1L));
        String vera = session("vera");
        String page = get(vera, "/users");
        assertTrue(page.contains("href=\"/users\"") && page.contains(">Users<"), "in the navigation");
        assertTrue(page.contains(">staff · 2 users</a>") && page.contains(">2 virtual servers</span>")
                && page.contains("href=\"/vservers/harbour\""), "the store, how many it holds and who asks it: " + page);
        assertTrue(page.contains(">j.meyer</a><div class=\"muted cert-sub\">Jonas Meyer · password</div>")
                && page.contains("<span class=\"badge bad\">disabled</span>") && page.contains("VLAN 120"),
                "name, full name, how it logs in, status, VLAN: " + page);
        assertFalse(page.contains("+ Add user"), "a viewer adds nobody");

        String drawer = get(vera, "/users?store=staff&selected=j.meyer");
        assertTrue(drawer.contains("<li>VLAN 120 <span class=\"muted\">from group staff</span></li>")
                && drawer.contains("<li>Weekdays 08:00 to 18:00 <span class=\"muted\">their own</span></li>")
                && drawer.contains("works with PEAP, PAP and TACACS+ (NT hash)")
                && drawer.contains("href=\"/audit?object=j.meyer\""), "the panel: " + drawer);
        assertFalse(drawer.contains("login-test") || drawer.contains("name=\"fullName\"")
                || get(vera, "/users?store=staff&selected=j.meyer&edit=true").contains("name=\"fullName\""),
                "a viewer neither tests nor edits");
        String ada = session("ada");
        assertTrue(get(ada, "/users?store=staff&selected=j.meyer").contains("/vservers/harbour/login-test?user=j.meyer"),
                "a test on any virtual server that asks the store");
        assertTrue(get(ada, "/users?store=staff&selected=j.meyer&edit=true").contains("name=\"fullName\" value=\"Jonas Meyer\""));
        post(vera).formParam("store", "staff").formParam("version", "1").formParam("fullName", "X")
                .when().post("/users/j.meyer/edit").then().statusCode(403);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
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
        assertTrue(shown.contains("value=\"" + FakeUsers.GENERATED + "\"") && shown.contains("shown once"),
                "the first password, once: " + shown);
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.startsWith("POST /users/staff null ") && sent.contains("\"generatePassword\":\"true\"")
                && sent.contains("\"passwordWorksWith\":\"peap\"") && sent.contains("\"expiration\":\"2027-03-31\""), sent);
        AuditEntry added = audit.recent(20).stream().filter(e -> "l.holm".equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("Users", added.area());
        assertEquals("Added user l.holm to store staff", added.sentence());
        assertEquals("generated, works with PEAP and PAP (NT hash)", added.details().get("password"));
        assertFalse(added.details().toString().contains(FakeUsers.GENERATED), "never the password");
        assertFalse(get(ada, "/users?store=staff&selected=l.holm").contains(FakeUsers.GENERATED),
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
        assertTrue(FakeUsers.USER_WRITES.isEmpty(), "nothing changed: nothing written");

        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Jonas Meyer")
                .formParam("groups", "staff, building").formParam("loginTime", "Wk0800-1800,Sa0900-1300")
                .formParam("replies", "Framed-IP-Address = 10.21.14.42").when().post("/users/j.meyer/edit").then()
                .statusCode(303).header("Location", containsString("done=saved&name=j.meyer"));
        String sent = FakeUsers.USER_WRITES.getLast();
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
        assertTrue(wrong.contains("That password or code is not right.") && FakeUsers.USER_WRITES.isEmpty(), wrong);
        String renewed = post(ada).formParam("store", "staff").formParam("confirmPassword", "ada")
                .formParam("passwordWorksWith", "pap").when().post("/users/j.meyer/password").then().statusCode(200)
                .extract().asString();
        assertTrue(renewed.contains("value=\"" + FakeUsers.GENERATED + "\"") && renewed.contains("PAP, TTLS-PAP and"
                + " TACACS+ only (bcrypt)"), renewed);
        assertTrue(FakeUsers.USER_WRITES.getLast().contains("\"passwordWorksWith\":\"pap\""));

        String disable = get(ada, "/users/j.meyer/disable?store=staff");
        assertTrue(disable.contains("refused from the next login") && disable.contains("name=\"confirmPassword\""),
                disable);
        int writes = FakeUsers.USER_WRITES.size();
        String refused = post(ada).formParam("store", "staff").formParam("confirmPassword", "nope")
                .formParam("disconnect", "on").when().post("/users/j.meyer/disable").then().statusCode(200).extract()
                .asString();
        assertTrue(refused.contains("That password or code is not right.") && FakeUsers.USER_WRITES.size() == writes,
                "a wrong password disables nobody");
        int coa = FakeServerApi.COA_CALLS.size();
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").formParam("disconnect", "on")
                .when().post("/users/j.meyer/disable").then().statusCode(303)
                .header("Location", containsString("done=disabled&name=j.meyer"));
        assertTrue(FakeUsers.USER_WRITES.getLast().contains("\"disabled\":\"true\""));
        assertTrue(FakeServerApi.COA_CALLS.size() > coa && FakeServerApi.COA_CALLS.getLast().contains("user=j.meyer"),
                "its sessions disconnected: " + FakeServerApi.COA_CALLS);
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Disabled user j.meyer")
                && e.kind() == AuditEntry.Kind.SECURITY && e.area().equals("Users")));

        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when().post("/users/j.meyer/delete")
                .then().statusCode(303).header("Location", containsString("done=deleted&name=j.meyer"));
        assertTrue(FakeUsers.USER_WRITES.getLast().startsWith("DELETE /users/staff/j.meyer 3"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted user j.meyer of store staff")
                && e.kind() == AuditEntry.Kind.DELETE));
    }
}
