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
        user("a-first", "staff", false); // before them in the whole list, so not counted on their pages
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
        assertTrue(next.contains(">off-50</a>") && !next.contains(">off-49</a>") && next.contains("51–60 of 60") && next.contains("&amp;show=disabled\">← Previous</a>")
                && !next.contains("← First"), next);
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
                && preview.contains("generated and shown once") && preview.contains("Group nope does not exist in this store: the user gets nothing"), preview);
        assertFalse(preview.contains("exists already"));
        user("j.meyer", "staff", false);
        String taken = post(ada).formParam("store", "staff").formParam("name", "j.meyer").when().post("/users/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(taken.contains("<b>j.meyer</b> exists already (Jonas Meyer)")
                && taken.contains("data-strip=\"j.meyer exists already\""), taken);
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
        assertFalse(drawer.contains("test-login") || drawer.contains("name=\"fullName\"")
                || get(vera, "/users?store=staff&selected=j.meyer&edit=true").contains("name=\"fullName\""),
                "a viewer neither tests nor edits");
        String ada = session("ada");
        assertTrue(get(ada, "/users?store=staff&selected=j.meyer").contains("hx-post=\"/users/j.meyer/test-login\""),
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
                "password").formParam("passwordFrom", "typed").formParam("password", "typed-secret-1").formParam("confirmPassword", "ada")
                .when().post("/users/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("letters, digits and . _ @ : + -") && refused.contains("aria-invalid=\"true\""),
                "the server's refusal under its field: " + refused);
        assertFalse(refused.contains("typed-secret-1"), "the password typed is not sent back");

        String shown = post(ada).formParam("store", "staff").formParam("name", "l.holm").formParam("fullName",
                "Lars Holm").formParam("groups", "contractors").formParam("logsInWith", "password")
                .formParam("passwordWorksWith", "peap").formParam("passwordFrom", "generate")
                .formParam("expiration", "2027-03-31").formParam("confirmPassword", "ada").when().post("/users/new").then().statusCode(200).extract().asString();
        assertTrue(shown.contains("value=\"" + FakeUsers.GENERATED + "\"") && shown.contains("shown once"),
                "the first password, once: " + shown);
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.startsWith("POST /users/staff null ") && sent.contains("\"generatePassword\":\"true\"")
                && sent.contains("\"passwordWorksWith\":\"peap\"") && sent.contains("\"expiration\":\"2027-03-31\""), sent);
        AuditEntry added = audit.recent(20).stream().filter(e -> "l.holm".equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("Users", added.area());
        assertEquals("Added user l.holm to store staff", added.sentence());
        assertEquals("generated, works with PEAP, PAP and TACACS+ (NT hash)", added.details().get("password"));
        assertFalse(added.details().toString().contains(FakeUsers.GENERATED), "never the password");
        assertFalse(get(ada, "/users?store=staff&selected=l.holm").contains(FakeUsers.GENERATED),
                "not shown again");
    }

    @Test
    void whatWouldLockTheUserOutIsSaidBeforeAndAfterSaving() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String missing = "Address pool no-such-pool does not exist: every login that names it is refused.";
        String passed = "The expiry date has passed: the user is refused from the moment you save.";
        for (String at : new String[] {"/users/preview", "/users/j.meyer/changes"}) {
            String said = post(ada).formParam("store", "staff").formParam("name", "l.holm")
                    .formParam("poolName", "no-such-pool").formParam("expiration", "2020-01-31").when().post(at).then()
                    .statusCode(200).extract().asString();
            assertTrue(said.contains(missing) && said.contains(passed), at + ": " + said);
            String fine = post(ada).formParam("store", "staff").formParam("name", "l.holm")
                    .formParam("expiration", "2099-01-31").when().post(at).then().extract().asString();
            assertFalse(fine.contains("notice warn"), at + ": " + fine);
        }
        FakeUsers.USERS.get("j.meyer").put("poolName", "no-such-pool").put("expiration", "2020-01-31");
        String panel = get(ada, "/users?selected=j.meyer&show=expired");
        assertTrue(panel.contains(missing) && panel.contains(">Expired 1</a>") && panel.contains(">Expires soon 0</a>")
                && panel.contains("1 of 1"), panel);
        FakeUsers.GROUPS.put("lab", new JsonObject().put("name", "lab").put("poolName", "no-such-pool").put("version", 1L));
        assertTrue(get(ada, "/users/groups?selected=lab").contains(missing));
    }

    @Test
    void aNameThatExistsIsSaidWithTheOtherProblems() {
        user("j.meyer", "staff", false);
        String page = post(session("ada")).formParam("store", "staff").formParam("name", "j.meyer")
                .formParam("passwordFrom", "generate").formParam("confirmPassword", "ada").formParam("simultaneousUse", "many").when().post("/users/new").then().statusCode(200).extract()
                .asString();
        assertTrue(page.contains("a user j.meyer exists already</span>") && page.contains("a whole number</span>"), page);
    }

    @Test
    void aShortPasswordIsRefusedAndAResetSaysSo() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String add = post(ada).formParam("store", "staff").formParam("name", "j.meyer").formParam("passwordFrom", "typed")
                .formParam("password", "seven77").when().post("/users/new").then().statusCode(200).extract().asString();
        assertTrue(add.contains("at least 8 characters</span>") && add.contains("a user j.meyer exists already")
                && !add.contains("seven77"), add);
        String reset = post(ada).formParam("store", "staff").formParam("confirmPassword", "ada")
                .formParam("password", "abc").when().post("/users/j.meyer/password").then().statusCode(200).extract()
                .asString();
        assertTrue(reset.contains("The new password: at least 8 characters."), reset);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").formParam("password", "eight888")
                .when().post("/users/j.meyer/password").then().statusCode(303).header("Location", containsString("done=reset"));
        assertTrue(get(ada, "/users?done=reset&name=j.meyer").contains("The password of j.meyer is reset"));
    }

    @Test
    void enablingIsASecurityEntryAsDisablingIs() {
        user("back.again", "staff", true);
        post(session("ada")).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/back.again/enable").then().statusCode(303);
        assertEquals(AuditEntry.Kind.SECURITY, audit.recent(20).stream().filter(e -> "back.again".equals(e.objectId()))
                .findFirst().orElseThrow().kind());
    }

    @Test
    void theDrawerSaysWhatSaveWouldChange() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String drawer = get(ada, "/users?selected=j.meyer&edit=true");
        assertTrue(drawer.contains("class=\"save-bar\"") && drawer.contains("Nothing changes yet."), drawer);
        String changes = post(ada).formParam("store", "staff").formParam("fullName", "Jonas Meyer")
                .formParam("groups", "staff, lab").when().post("/users/j.meyer/changes").then().statusCode(200)
                .extract().asString();
        assertTrue(changes.contains("groups:</span> staff → staff, lab")
                && changes.contains("allowed hours:</span> Wk0800-1800 → none") && !changes.contains("full name"), changes);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(session("vera")).formParam("store", "staff").when().post("/users/j.meyer/changes").then().statusCode(403);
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
                .formParam("replies", "Framed-IP-Address = 10.21.14.42").formParam("confirmPassword", "ada").when().post("/users/j.meyer/edit").then()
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
    void addingAUserAsksForThePasswordUnlessItWasTypedAMomentAgo() {
        String ada = session("ada");
        assertTrue(get(ada, "/users/new").contains("name=\"confirmPassword\""));
        for (String typed : new String[] {"", "nope"}) {
            String asked = post(ada).formParam("store", "staff").formParam("name", "new.one").formParam("fullName", "New One")
                    .formParam("passwordFrom", "generate").formParam("confirmPassword", typed).when().post("/users/new").then()
                    .statusCode(200).extract().asString();
            assertTrue(asked.contains(typed.isEmpty() ? "Your password, to confirm it.</span>" : "That password or code is not right.</span>")
                    && asked.contains("value=\"New One\""), asked);
        }
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(ada).formParam("store", "staff").formParam("name", "new.one").formParam("logsInWith", "certificate")
                .formParam("confirmPassword", "ada").when().post("/users/new").then().statusCode(303);
        assertFalse(get(ada, "/users/new").contains("name=\"confirmPassword\""), "typed a moment ago");
        post(ada).formParam("store", "staff").formParam("name", "new.two").formParam("logsInWith", "certificate")
                .when().post("/users/new").then().statusCode(303);
        assertTrue(FakeUsers.USERS.containsKey("new.two"));
    }

    @Test
    void changingGroupsAsksForThePasswordAndKeepsWhatWasTyped() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String changes = post(ada).formParam("store", "staff").formParam("fullName", "Jonas Meyer").formParam("groups", "staff")
                .when().post("/users/j.meyer/changes").then().statusCode(200).extract().asString();
        assertTrue(changes.contains("allowed hours") && !changes.contains("data-asks"), "no other group: " + changes);
        assertTrue(post(ada).formParam("store", "staff").formParam("groups", "lab").when().post("/users/j.meyer/changes").then()
                .statusCode(200).extract().asString().contains(" data-asks>"), "asked before Save");
        assertTrue(post(ada).formParam("store", "staff").formParam("groups", "staff").formParam("replies",
                "Tunnel-Private-Group-Id = 9").when().post("/users/j.meyer/changes").then().statusCode(200).extract().asString()
                .contains(" data-asks>"), "their own VLAN is access too");
        assertTrue(post(ada).formParam("store", "staff").formParam("version", "1").formParam("groups", "staff")
                .formParam("replies", "Tunnel-Private-Group-Id = 9").when().post("/users/j.meyer/edit").then().statusCode(200)
                .extract().asString().contains("Your password, to confirm it."));
        String asked = post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Typed Name")
                .formParam("groups", "staff, lab").when().post("/users/j.meyer/edit").then().statusCode(200).extract()
                .asString();
        assertTrue(asked.contains("Your password, to confirm it.") && asked.contains("name=\"fullName\" value=\"Typed Name\"")
                && asked.contains("name=\"groups\" value=\"staff, lab\"") && asked.contains(" data-asks>") && asked.contains("data-asked><div")
                && asked.contains("name=\"version\" value=\"1\""), asked);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Typed Name")
                .formParam("groups", "staff").when().post("/users/j.meyer/edit").then().statusCode(303)
                .header("Location", containsString("done=saved"));
        post(ada).formParam("store", "staff").formParam("version", "2").formParam("groups", "lab").formParam("confirmPassword", "ada")
                .when().post("/users/j.meyer/edit").then().statusCode(303).header("Location", containsString("done=saved"));
        assertEquals("lab", FakeUsers.USERS.get("j.meyer").getString("groups"));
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

    @Test
    void aTestLoginIsAnsweredInThePanel() {
        user("j.meyer", "staff", false);
        String ada = session("ada");
        String rejected = post(ada).formParam("store", "staff").formParam("virtualServer", "harbour")
                .formParam("testPassword", "wrong-pass").when().post("/users/j.meyer/test-login").then().statusCode(200)
                .extract().asString();
        assertTrue(rejected.startsWith("<div id=\"user-tested\"") && rejected.contains("Would be rejected: wrong password")
                && !rejected.contains("wrong-pass"), rejected);
        assertTrue(rejected.contains("back=%2Fusers%3Fstore%3Dstaff%26selected%3Dj.meyer"), "every step, and back: " + rejected);
        assertTrue(io.restassured.RestAssured.given().cookie(io.radiusward.console.session.SessionTokens.COOKIE, ada).queryParam("back", "/users?store=staff&selected=j.meyer").when()
                .get("/vservers/harbour/login-test").then().statusCode(200).extract().asString()
                .contains("href=\"/users?store=staff&amp;selected=j.meyer\">← User</a>"));
        String elsewhere = post(ada).formParam("store", "staff").formParam("virtualServer", "not-its").when()
                .post("/users/j.meyer/test-login").then().statusCode(200).extract().asString();
        assertTrue(elsewhere.contains("Choose a virtual server that asks this store."), elsewhere);
        post(session("vera")).formParam("store", "staff").formParam("virtualServer", "harbour").when()
                .post("/users/j.meyer/test-login").then().statusCode(403);
    }

    @Test
    void aLargeStoreIsReadInPagesAndCountedOnce() {
        for (int i = 0; i < 1203; i++) {
            user("u-%04d".formatted(i), "staff", false);
        }
        String vera = session("vera");
        FakeUsers.LISTS.clear();
        String first = get(vera, "/users");
        assertTrue(first.contains(">u-0049</a>") && !first.contains(">u-0050</a>") && first.contains("&amp;after=u-0049\"")
                && first.contains("1,203 users</a>") && first.contains(">Disabled 0</a>"), first);
        assertEquals(1, FakeUsers.LISTS.stream().filter(q -> !q.contains("total=false")).count(), FakeUsers.LISTS.toString());
        assertEquals(3, FakeUsers.LISTS.size(), "500 at a time: " + FakeUsers.LISTS);
        String last = get(vera, "/users?after=u-1199");
        assertTrue(last.contains(">u-1200</a>") && last.contains(">u-1202</a>") && !last.contains(">u-1199</a>")
                && last.contains("1,203 users</a>") && last.contains("1,201–1,203 of 1,203") && !last.contains("after=u-1202"), last);
    }

    @Test
    void theListIsSortedByExpiryOverItsPages() {
        for (int i = 0; i < 55; i++) {
            user("u-%02d".formatted(i), "staff", false);
            FakeUsers.USERS.get("u-%02d".formatted(i)).put("expiration", java.time.LocalDate.of(2028, 3, 1).minusDays(i)
                    .toString());
        }
        user("a-never", "staff", false);
        String vera = session("vera");
        String soonest = get(vera, "/users?sort=expires");
        assertTrue(soonest.indexOf(">u-54</a>") > 0 && soonest.indexOf(">u-54</a>") < soonest.indexOf(">u-53</a>")
                && !soonest.contains(">a-never</a>") && soonest.contains("aria-sort=\"ascending\"")
                && soonest.contains("&amp;sort=expires&amp;after=u-05\"") && soonest.contains("&amp;sort=expires-desc\""), soonest);
        String rest = get(vera, "/users?sort=expires&after=u-05");
        assertTrue(rest.indexOf(">u-04</a>") > 0 && rest.indexOf(">u-00</a>") < rest.indexOf(">a-never</a>"), rest);
        String latest = get(vera, "/users?sort=expires-desc&after=u-49");
        assertTrue(latest.indexOf(">u-54</a>") < latest.indexOf(">a-never</a>"), "never is last either way: " + latest);
        assertFalse(get(vera, "/users?sort=login").contains("sort=login"), "no log: no order by login");
    }

    @Test
    void aPanelGoesBackToThePageItCameFrom() {
        FakeUsers.USERS.clear();
        for (int i = 0; i < 60; i++) {
            FakeUsers.USERS.put("p-%02d".formatted(i), new JsonObject().put("name", "p-%02d".formatted(i)).put("fullName", "")
                    .put("groups", "").put("password", "nt").put("disabled", false).put("replies", "").put("version", 1L));
        }
        String ada = session("ada");
        String panel = get(ada, "/users?store=staff&sort=expires&after=p-49&selected=p-51&edit=true");
        assertTrue(panel.contains("name=\"back\" value=\"&amp;sort=expires&amp;after=p-49\""), panel);
        String back = "&sort=expires&after=p-49";
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("fullName", "Pia").formParam("back", back).when()
                .post("/users/p-51/edit").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("&done=saved&name=p-51" + back));
        String asked = post(ada).formParam("store", "staff").formParam("version", "2").formParam("fullName", "Pia")
                .formParam("groups", "staff").formParam("back", back).when().post("/users/p-51/edit").then().statusCode(200)
                .extract().asString();
        assertTrue(asked.contains("51–60 of 60") && asked.contains("name=\"back\" value=\"&amp;sort=expires&amp;after=p-49\""), asked);
        for (String page : new String[] {"password", "disable", "delete"}) {
            String html = io.restassured.RestAssured.given().urlEncodingEnabled(false).cookie(io.radiusward.console.session.SessionTokens.COOKIE, ada).when()
                    .get("/users/p-51/" + page + "?store=staff&back=%26sort%3Dexpires%26after%3Dp-49").then().statusCode(200).extract().asString();
            assertTrue(html.contains("/users?store=staff&amp;sort=expires&amp;after=p-49&amp;selected=p-51"), page + ": " + html);
        }
        post(ada).formParam("store", "staff").formParam("back", back).formParam("confirmPassword", "ada").when()
                .post("/users/p-51/disable").then().statusCode(303).header("Location", org.hamcrest.Matchers.endsWith(back));
        post(ada).formParam("store", "staff").formParam("back", "&done=deleted&name=x").formParam("confirmPassword", "ada").when()
                .post("/users/p-51/enable").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("deleted")));
    }
}
