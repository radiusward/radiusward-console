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

/** Users → Groups (ADR 0083): listed, added, changed and deleted through the servers' API; audited in words. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class GroupsPageTest {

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
        FakeServerApi.GROUPS.clear();
        FakeServerApi.USER_WRITES.clear();
        FakeServerApi.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120")
                .put("loginTime", "Wk0800-1800").put("simultaneousUse", "2").put("sessionTimeout", "28800")
                .put("onlyWhen", "").put("replies", "").put("members", 12L).put("version", 1L));
    }

    @Test
    void groupsAreListedWithWhatTheyGiveAndChangedInTheirOwnWords() {
        String vera = session("vera");
        String page = get(vera, "/users/groups");
        assertTrue(page.contains(">Devices (MAC)</a><a href=\"/users/groups?store=staff\" aria-current=\"true\">Groups</a>")
                && page.contains(">staff</a>") && page.contains("<td class=\"mono\">120</td>")
                && page.contains("Wk0800-1800 · 2 devices") && page.contains("8 h sessions"), page);
        assertFalse(page.contains("+ New group"), "a viewer adds none");
        String drawer = get(vera, "/users/groups?store=staff&selected=staff");
        assertTrue(drawer.contains("name=\"sessionTime\" value=\"8h\"") && drawer.contains("12 members")
                && drawer.contains("href=\"/users?store=staff&amp;group=staff\""), drawer);

        String ada = session("ada");
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "120")
                .formParam("loginTime", "Wk0800-1800").formParam("simultaneousUse", "2").formParam("sessionTime", "8h")
                .when().post("/users/groups/staff/edit").then().statusCode(303)
                .header("Location", containsString("done=unchanged"));
        assertTrue(FakeServerApi.USER_WRITES.isEmpty(), "nothing changed: nothing written");
        post(ada).formParam("store", "staff").formParam("version", "1").formParam("vlan", "130")
                .formParam("loginTime", "Wk0800-1800").formParam("simultaneousUse", "2").formParam("sessionTime", "90m")
                .formParam("onlyWhen", "NAS-Port-Type == Ethernet").when().post("/users/groups/staff/edit").then()
                .statusCode(303).header("Location", containsString("done=saved&name=staff"));
        String sent = FakeServerApi.USER_WRITES.getLast();
        assertTrue(sent.startsWith("PUT /users/groups/staff/staff 1 ") && sent.contains("\"sessionTimeout\":\"5400\"")
                && sent.contains("\"vlan\":\"130\""), sent);
        AuditEntry changed = audit.recent(20).stream().filter(e -> "staff".equals(e.objectId())
                && "group".equals(e.objectType())).findFirst().orElseThrow();
        assertEquals("120 → 130", changed.details().get("VLAN"));
        assertEquals("8 h → 90 min", changed.details().get("session time"));
        assertEquals("none → NAS-Port-Type == Ethernet", changed.details().get("only when"));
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
        assertTrue(FakeServerApi.GROUPS.containsKey("cameras"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Added group cameras to store staff")
                && "170".equals(e.details().get("VLAN"))));

        String sure = get(ada, "/users/groups/staff/delete?store=staff");
        assertTrue(sure.contains("no longer put on VLAN 120") && sure.contains("<b>12 users</b> are taken out of it")
                && sure.contains("name=\"confirmPassword\""), sure);
        String wrong = post(ada).formParam("store", "staff").formParam("confirmPassword", "nope")
                .when().post("/users/groups/staff/delete").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.GROUPS.containsKey("staff"));
        post(ada).formParam("store", "staff").formParam("confirmPassword", "ada").when()
                .post("/users/groups/staff/delete").then().statusCode(303)
                .header("Location", containsString("done=deleted&name=staff"));
        assertFalse(FakeServerApi.GROUPS.containsKey("staff"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().equals("Deleted group staff of store staff")
                && e.kind() == AuditEntry.Kind.DELETE && "12 taken out of it".equals(e.details().get("members"))));
    }
}
