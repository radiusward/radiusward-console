/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Users of a directory (ADR 0083): read-only, found by name; blocked here through the store asked before it. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class DirectoryUsersPageTest {

    @Inject
    AuditLog audit;

    @BeforeEach
    void on() {
        FakeUsers.WITH_DIRECTORY.set(true);
        FakeUsers.USERS.clear();
        FakeUsers.USER_WRITES.clear();
    }

    @AfterEach
    void off() {
        FakeUsers.WITH_DIRECTORY.set(false);
    }

    @Test
    void aDirectorysPeopleAreShownReadOnlyAndBlockedHere() {
        String vera = session("vera");
        assertTrue(get(vera, "/users").contains(">ad · directory, read-only · 2</a>"), "the store choice names the directory");
        String page = get(vera, "/users?store=ad");
        assertTrue(page.contains(">c.dupont</a><div class=\"muted cert-sub\">Claire Dupont</div>")
                && page.contains("<span class=\"badge bad\">disabled in the directory</span>")
                && page.contains("read-only here"), page);
        assertTrue(!page.contains(">krbtgt</a>") && page.contains("1 built-in account left out")
                && get(vera, "/users?store=ad&builtin=true").contains(">krbtgt</a>"), "no person, but one click away");
        for (String tab : new String[] {"/users/devices", "/users/groups"}) {
            String other = get(vera, tab);
            assertTrue(other.contains(">ad · directory, people only</span>")
                    && !other.contains("href=\"/users?store=ad\""), "named on every tab, but no jump to People: " + other);
        }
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
        assertTrue(wrong.contains("That password or code is not right.") && FakeUsers.USER_WRITES.isEmpty());
        post(ada).formParam("store", "ad").formParam("confirmPassword", "ada").when().post("/users/c.dupont/block")
                .then().statusCode(303).header("Location", containsString("done=blocked&name=c.dupont"));
        String sent = FakeUsers.USER_WRITES.getLast();
        assertTrue(sent.startsWith("POST /users/staff null ") && sent.contains("\"name\":\"c.dupont\"")
                && sent.contains("\"disabled\":\"true\"") && sent.contains("\"logsInWith\":\"certificate\"")
                && !sent.contains("generatePassword"), "a refusing entry without a password: " + sent);
        assertTrue(get(ada, "/users?store=ad").contains("<span class=\"badge bad\">blocked here</span>"));
        assertTrue(audit.recent(20).stream().anyMatch(e -> e.kind() == AuditEntry.Kind.SECURITY
                && e.sentence().startsWith("Blocked ad user c.dupont here")));

        post(ada).formParam("store", "ad").formParam("confirmPassword", "ada").when().post("/users/c.dupont/unblock")
                .then().statusCode(303).header("Location", containsString("done=unblocked"));
        assertTrue(FakeUsers.USER_WRITES.getLast().startsWith("DELETE /users/staff/c.dupont 1"));
        assertFalse(FakeUsers.USERS.containsKey("c.dupont"));
    }

    @Test
    void aSearchLooksInEveryStore() {
        FakeUsers.USERS.put("c.local", new io.vertx.core.json.JsonObject().put("name", "c.local").put("fullName", "Local C")
                .put("groups", "staff").put("password", "nt").put("version", 1L));
        String vera = session("vera");
        String fromStaff = get(vera, "/users?store=staff&q=c.");
        assertTrue(fromStaff.contains("<span class=\"chip\">staff</span>")
                && fromStaff.contains("href=\"/users?store=ad&amp;q=c.&amp;selected=c.dupont\">c.dupont</a>")
                && fromStaff.contains("<span class=\"chip muted\">ad</span>") && !fromStaff.contains(">krbtgt</a>"), fromStaff);
        String fromAd = get(vera, "/users?store=ad&q=c.");
        assertTrue(fromAd.contains("href=\"/users?store=staff&amp;q=c.&amp;selected=c.local\">c.local</a>"), fromAd);
        String plain = get(vera, "/users?store=staff");
        assertFalse(plain.contains(">c.dupont</a>") || plain.contains("<th>Store</th>"), "only when searching");
        assertFalse(get(vera, "/users?store=staff&q=c.&group=staff").contains(">c.dupont</a>"), "a group is one store's");
    }
}
