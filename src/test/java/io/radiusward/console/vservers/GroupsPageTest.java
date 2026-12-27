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

/** Users → Groups (ADR 0083): listed, added, changed and deleted through the servers' API; audited in words. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class GroupsPageTest {

    @Inject
    AuditLog audit;

    @BeforeEach
    void reset() {
        FakeUsers.GROUPS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120")
                .put("loginTime", "Wk0800-1800").put("simultaneousUse", "2").put("sessionTimeout", "28800")
                .put("onlyWhen", "").put("replies", "").put("members", 12L).put("version", 1L));
    }

    @Test
    void groupsAreListedWithWhatTheyGiveAndChangedInTheirOwnWords() {
        String vera = session("vera");
        String page = get(vera, "/users/groups");
        assertTrue(page.contains(">Devices (MAC)</a><a href=\"/users/groups?store=staff\" aria-current=\"true\">Groups</a>")
                && page.contains(">staff</a>") && page.contains("Wk0800-1800 · 2 devices · 8 h sessions") && page.contains("<td class=\"mono\">120</td>")
                && page.contains("Wk0800-1800 · 2 devices") && page.contains("8 h sessions"), page);
        assertFalse(page.contains("+ New group"), "a viewer adds none");
        String drawer = get(vera, "/users/groups?store=staff&selected=staff");
        assertTrue(drawer.contains("What members get") && drawer.contains("<li>VLAN 120</li>")
                && drawer.contains("<li>Logs in again after 8 h</li>") && drawer.contains("12 members")
                && !drawer.contains("name=\"sessionTime\"")
                && !get(vera, "/users/groups?store=staff&selected=staff&edit=true").contains("name=\"sessionTime\"")
                && get(session("ada"), "/users/groups?store=staff&selected=staff&edit=true")
                        .contains("name=\"sessionTime\" value=\"8h\"")
                && drawer.contains("href=\"/users?store=staff&amp;group=staff\""), drawer);

        String ada = session("ada");
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "120")
                .formParam("loginTime", "Wk0800-1800").formParam("simultaneousUse", "2").formParam("sessionTime", "8h")
                .when().post("/users/groups/staff/edit").then().statusCode(303)
                .header("Location", containsString("done=unchanged"));
        assertTrue(FakeUsers.USER_WRITES.isEmpty(), "nothing changed: nothing written");
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "130")
                .formParam("loginTime", "Wk0800-1800").formParam("simultaneousUse", "2").formParam("sessionTime", "90m")
                .formParam("onlyWhen", "NAS-Port-Type == Ethernet").formParam("confirmPassword", "ada").when().post("/users/groups/staff/edit").then()
                .statusCode(303).header("Location", containsString("done=saved&name=staff"));
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.startsWith("PUT /users/groups/staff/staff 1 ") && sent.contains("\"sessionTimeout\":\"5400\"")
                && sent.contains("\"vlan\":\"130\""), sent);
        AuditEntry changed = audit.recent(20).stream().filter(e -> "staff".equals(e.objectId())
                && "group".equals(e.objectType())).findFirst().orElseThrow();
        assertEquals("120 → 130", changed.details().get("VLAN"));
        assertEquals("8 h → 90 min", changed.details().get("session time"));
        assertEquals("none → NAS-Port-Type == Ethernet", changed.details().get("only when"));
    }

    @Test
    void aGroupsMissingPoolIsSaidBeforeSavingAndErrorsInThePagesWords() {
        String ada = session("ada");
        String missing = "Address pool nope does not exist: every login that names it is refused.";
        assertTrue(get(ada, "/users/groups/new").contains("id=\"user-changes\""));
        String fresh = post(ada).formParam("store", "staff").formParam("name", "lab").formParam("poolName", "nope").when()
                .post("/users/groups/changes").then().statusCode(200).extract().asString();
        assertTrue(fresh.contains(missing) && fresh.contains("address pool:</span> nope"), fresh);
        String edit = post(ada).formParam("store", "staff").formParam("editing", "staff").formParam("vlan", "130").when()
                .post("/users/groups/changes").then().statusCode(200).extract().asString();
        assertTrue(edit.contains("VLAN:</span> 120 → 130") && !edit.contains("notice warn"), edit);
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        assertEquals("Session time: a time such as 8h, 90m or 28800 (seconds). Only when: each line compares an attribute with a value,"
                + " such as NAS-Port-Type == Virtual.",
                Users.said(new Users.Outcome(-1, null, java.util.List.of(
                        new VirtualServerForm.Problem("sessionTimeout", "seconds, such as 28800 for 8 hours"),
                        new VirtualServerForm.Problem("onlyWhen", "onlyWhen: expected an operator (:=) at column 6")), false, null)));
        post(session("vera")).formParam("store", "staff").when().post("/users/groups/changes").then().statusCode(403);
    }

    @Test
    void changingAGroupAsksForThePasswordAndKeepsWhatWasTyped() {
        String ada = session("ada");
        String changes = post(ada).formParam("store", "staff").formParam("editing", "staff").formParam("vlan", "177").when()
                .post("/users/groups/changes").then().statusCode(200).extract().asString();
        assertTrue(changes.contains(" data-asks>"), changes);
        for (String typed : new String[] {"", "nope"}) {
            String asked = post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "177")
                    .formParam("confirmPassword", typed).when().post("/users/groups/staff/edit").then().statusCode(200).extract()
                    .asString();
            assertTrue(asked.contains(typed.isEmpty() ? "Your password, to confirm it." : "That password or code is not right.")
                    && asked.contains("name=\"vlan\" value=\"177\"") && asked.contains("data-asked><div"), asked);
        }
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "177")
                .formParam("confirmPassword", "ada").when().post("/users/groups/staff/edit").then().statusCode(303);
        post(ada).formParam("store", "staff").formParam("version", "2").formParam("vlan", "178").when()
                .post("/users/groups/staff/edit").then().statusCode(303).header("Location", containsString("done=saved"));
        assertEquals("178", FakeUsers.GROUPS.get("staff").getString("vlan"), "typed a moment ago");
    }

    @Test
    void aRefusedSaveKeepsWhatWasTyped() {
        String refused = post(session("ada")).formParam("store", "staff").formParam("version", "1").formParam("vlan", "177")
                .formParam("onlyWhen", "NAS-Port").formParam("confirmPassword", "ada").when().post("/users/groups/staff/edit").then().statusCode(200).extract()
                .asString();
        assertTrue(refused.contains("name=\"vlan\" value=\"177\"") && refused.contains(">NAS-Port</textarea>")
                && refused.contains("Not saved. Only when: each line compares") && !refused.contains("onlyWhen:")
                && refused.contains("name=\"version\" value=\"1\"") && refused.contains("VLAN:</span> 120 → 177"), refused);
    }

    @Test
    void aGroupOnlyNamedOnUsersIsMarked() {
        FakeUsers.GROUPS.put("ghost", new io.vertx.core.json.JsonObject().put("name", "ghost").put("members", 1L)
                .put("version", 0L));
        String ada = session("ada");
        String list = get(ada, "/users/groups?store=staff&selected=ghost");
        assertTrue(list.contains("ghost</a> <span class=\"badge warn\">not defined</span>")
                && list.contains("no group ghost is defined"), list);
        assertFalse(get(ada, "/users/groups?store=staff&selected=staff").contains("no group staff is defined"));
        Users.Group ghost = Users.group(FakeUsers.GROUPS.get("ghost"));
        UserForm f = new UserForm("a", "", "ghost", "password", "peap", "", true, false, "", "", "", "", "");
        assertEquals(java.util.List.of("ghost"), UserGets.of(f, java.util.List.of(ghost)).unknownGroups(),
                "still warned of when another user names it already");
    }

    @Test
    void aGroupIsAddedAndDeletedWithThePassword() {
        String ada = session("ada");
        String refused = post(ada).formParam("store", "staff").formParam("name", "cameras").formParam("vlan", "99999")
                .when().post("/users/groups/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("a VLAN from 1 to 4094") && refused.contains("aria-invalid=\"true\""), refused);
        post(ada).formParam("store", "staff").formParam("name", "cameras").formParam("vlan", "170")
                .formParam("sessionTime", "4h").when().post("/users/groups/new").then().statusCode(303)
                .header("Location", containsString("done=added&name=cameras"));
        assertTrue(FakeUsers.GROUPS.containsKey("cameras"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Added group cameras to store staff")
                && "170".equals(e.details().get("VLAN"))));

        String sure = get(ada, "/users/groups/staff/delete?store=staff");
        assertTrue(sure.contains("no longer put on VLAN 120") && sure.contains("<b>12 users</b> are taken out of it")
                && sure.contains("name=\"confirmPassword\""), sure);
        String wrong = post(ada).formParam("store", "staff").formParam("confirmPassword", "nope")
                .when().post("/users/groups/staff/delete").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeUsers.GROUPS.containsKey("staff"));
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/groups/staff/delete").then().statusCode(303)
                .header("Location", containsString("done=deleted&name=staff"));
        assertFalse(FakeUsers.GROUPS.containsKey("staff"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted group staff of store staff")
                && e.kind() == AuditEntry.Kind.DELETE && "12 taken out of it".equals(e.details().get("members"))));
    }

    @Test
    void aGroupsPanelNamesItsMembers() {
        FakeUsers.USERS.put("m.one", new JsonObject().put("name", "m.one").put("fullName", "Member One")
                .put("groups", "staff").put("version", 1L));
        try {
            String panel = get(session("vera"), "/users/groups?store=staff&selected=staff");
            assertTrue(panel.contains("selected=m.one\">m.one</a> <span class=\"muted\">Member One</span>"), panel);
        } finally {
            FakeUsers.USERS.remove("m.one");
        }
    }
}
