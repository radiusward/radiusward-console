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

/** Several users of the list changed at once. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class SelectedUsersPageTest {

    @Inject
    AuditLog audit;

    @BeforeEach
    void three() {
        FakeUsers.USERS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.GROUPS.clear();
        for (String n : new String[] {"c.novak", "t.berg", "x.other"}) {
            FakeUsers.USERS.put(n, new JsonObject().put("name", n).put("fullName", "").put("groups", "contractors")
                    .put("password", "nt").put("disabled", false).put("replies", "").put("version", 1L));
        }
        for (String g : new String[] {"contractors", "building"}) {
            FakeUsers.GROUPS.put(g, new JsonObject().put("name", g).put("vlan", "140").put("version", 1L));
        }
    }

    private static io.restassured.specification.RequestSpecification two(String as) {
        return post(as).formParam("store", "staff").formParam("name", "c.novak", "t.berg", "gone");
    }

    @Test
    void theyAreAddedToAGroupAfterTheirOwnEachWithItsAuditEntry() {
        String ada = session("ada");
        assertTrue(get(ada, "/users").contains("data-picks") && !get(session("vera"), "/users").contains("data-picks"));
        String form = two(ada).when().post("/users-selected/group").then().statusCode(200).extract().asString();
        assertTrue(form.contains("2 users selected") && form.contains(">building</option>")
                && form.contains("name=\"confirmPassword\""), form);
        FakeUsers.USERS.get("t.berg").put("groups", "contractors, building");
        String none = two(ada).formParam("group", "nope").formParam("confirmPassword", "ada").when()
                .post("/users-selected/group/run").then().statusCode(200).extract().asString();
        assertTrue(none.contains("Choose a group.") && FakeUsers.USER_WRITES.isEmpty(), none);
        String wrong = two(ada).formParam("group", "building").formParam("confirmPassword", "nope").when()
                .post("/users-selected/group/run").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeUsers.USER_WRITES.isEmpty(), wrong);
        String done = two(ada).formParam("group", "building").formParam("confirmPassword", "ada").when()
                .post("/users-selected/group/run").then().statusCode(200).extract().asString();
        assertTrue(done.contains("<b>1</b> added to group building · 1 not changed") && done.contains("already in it"), done);
        assertEquals("contractors, building", FakeUsers.USERS.get("c.novak").getString("groups"));
        assertEquals("contractors", FakeUsers.USERS.get("x.other").getString("groups"), "not selected");
        assertTrue(audit.recent(20).stream().anyMatch(e -> "c.novak".equals(e.objectId())
                && "contractors → contractors, building".equals(e.details().get("groups"))));
    }

    @Test
    void theirExpiryIsADayFromTodayOn() {
        String ada = session("ada");
        for (String bad : new String[] {"", "2027-02-31", "2020-01-01"}) {
            assertTrue(two(ada).formParam("expiration", bad).formParam("confirmPassword", "ada").when()
                    .post("/users-selected/expiry/run").then().statusCode(200).extract().asString()
                    .contains("Choose a day from today on."), bad);
        }
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        String done = two(ada).formParam("expiration", "2099-12-31").formParam("confirmPassword", "ada").when()
                .post("/users-selected/expiry/run").then().statusCode(200).extract().asString();
        assertTrue(done.contains("<b>2</b> now expire at the end of 31 Dec 2099"), done);
        assertEquals("2099-12-31", FakeUsers.USERS.get("t.berg").getString("expiration"));
        assertTrue(FakeUsers.USER_WRITES.stream().noneMatch(w -> w.contains("assword\":\"")), "passwords untouched");
    }

    @Test
    void theyGoBackToTheListAsItWas() {
        String ada = session("ada");
        assertTrue(get(ada, "/users?sort=expires&q=n").contains("name=\"keep\" value=\"&amp;q=n&amp;sort=expires\""));
        String form = two(ada).formParam("keep", "&q=n&sort=expires").formParam("after", "a+b").when()
                .post("/users-selected/expiry").then().statusCode(200).extract().asString();
        String list = "href=\"/users?store=staff&amp;q=n&amp;sort=expires&amp;after=a%2Bb";
        assertEquals(3, form.split(java.util.regex.Pattern.quote(list + "\""), -1).length, "both Cancels: " + form);
        assertTrue(form.contains("name=\"keep\" value=\"&amp;q=n&amp;sort=expires\""), form);
        String done = two(ada).formParam("keep", "&q=n&sort=expires").formParam("after", "a+b").formParam("expiration", "2099-12-31")
                .formParam("confirmPassword", "ada").when().post("/users-selected/expiry/run").then().statusCode(200).extract()
                .asString();
        assertTrue(done.contains(list + "\">Done</a>") && done.contains(list + "&amp;selected=t.berg\""), done);
        assertFalse(two(ada).formParam("keep", "&done=deleted&name=x").when().post("/users-selected/expiry").then()
                .statusCode(200).extract().asString().contains("done=deleted"), "only what the list carries");
    }

    @Test
    void disconnectIsForThoseWhoTickItAndSaysOnlyWhatWasOpen() {
        FakeUsers.USERS.put("d.silva", FakeUsers.USERS.get("t.berg").copy().put("name", "d.silva"));
        String ada = session("ada");
        String form = two(ada).when().post("/users-selected/disable").then().statusCode(200).extract().asString();
        assertTrue(form.contains("name=\"disconnect\">") && !form.contains("name=\"disconnect\" checked"), form);
        String done = post(ada).formParam("store", "staff").formParam("name", "c.novak", "d.silva").formParam("disconnect", "on")
                .formParam("confirmPassword", "ada").when().post("/users-selected/disable/run").then().statusCode(200).extract()
                .asString();
        assertTrue(done.contains("Its sessions: none was open.") && done.contains("session ended")
                && !done.contains("no active session"), done);
        assertTrue(audit.recent(20).stream().noneMatch(e -> e.sentence().startsWith("Disconnected c.novak")), "nothing was sent");
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.sentence().startsWith("Disconnected d.silva")));
    }

    @Test
    void disablingAsksForThePasswordEveryTime() {
        String ada = session("ada");
        two(ada).formParam("expiration", "2099-12-31").formParam("confirmPassword", "ada").when()
                .post("/users-selected/expiry/run").then().statusCode(200);
        FakeUsers.USER_WRITES.clear();
        String asked = two(ada).when().post("/users-selected/disable/run").then().statusCode(200).extract().asString();
        assertTrue(asked.contains("name=\"confirmPassword\"") && FakeUsers.USER_WRITES.isEmpty(), asked);
        String done = two(ada).formParam("confirmPassword", "ada").when().post("/users-selected/disable/run").then()
                .statusCode(200).extract().asString();
        assertTrue(done.contains("<b>2</b> disabled"), done);
        assertEquals(2, FakeUsers.USER_WRITES.size());
        assertEquals(AuditEntry.Kind.SECURITY, audit.recent(20).stream().filter(e -> "t.berg".equals(e.objectId())).findFirst()
                .orElseThrow().kind());
        two(session("vera")).when().post("/users-selected/disable/run").then().statusCode(403);
    }

    @Test
    void enablingLetsThoseDisabledInAgainAndAsksForThePasswordEveryTime() {
        FakeUsers.USERS.get("c.novak").put("disabled", true).put("expiration", "2099-12-31");
        String ada = session("ada");
        assertTrue(get(ada, "/users").contains("formaction=\"/users-selected/enable\""));
        two(ada).formParam("group", "contractors").formParam("confirmPassword", "ada").when()
                .post("/users-selected/group/run").then().statusCode(200);
        String form = two(ada).when().post("/users-selected/enable").then().statusCode(200).extract().asString();
        assertTrue(form.contains("Enable 2 users") && form.contains("name=\"confirmPassword\"")
                && !form.contains("name=\"disconnect\"") && !form.contains("vs-danger"), form);
        two(ada).when().post("/users-selected/enable/run").then().statusCode(200);
        assertTrue(FakeUsers.USER_WRITES.isEmpty(), "not without the password");
        String done = two(ada).formParam("confirmPassword", "ada").when().post("/users-selected/enable/run").then()
                .statusCode(200).extract().asString();
        assertTrue(done.contains("<b>1</b> enabled") && done.contains("1 not changed") && done.contains("was not disabled"), done);
        assertFalse(FakeUsers.USERS.get("c.novak").getBoolean("disabled"));
        assertEquals("contractors", FakeUsers.USERS.get("c.novak").getString("groups"));
        assertEquals("2099-12-31", FakeUsers.USERS.get("c.novak").getString("expiration"), "the rest stays");
        AuditEntry entry = audit.recent(20).stream().filter(e -> "c.novak".equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("Enabled user c.novak", entry.sentence());
        assertEquals(AuditEntry.Kind.SECURITY, entry.kind());
    }
}
