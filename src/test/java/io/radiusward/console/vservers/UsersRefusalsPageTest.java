/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonObject;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The Users pages when the servers or a store refuse, fail or do not answer: said so, and nobody is called gone. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class UsersRefusalsPageTest {

    private static final String SILENT = "The RADIUS servers' management API does not answer.";

    @BeforeEach
    void reset() {
        FakeUsers.USERS.clear();
        FakeUsers.GROUPS.clear();
        FakeUsers.USER_WRITES.clear();
        FakeUsers.USERS.put("j.meyer", new JsonObject().put("name", "j.meyer").put("fullName", "Jonas Meyer")
                .put("groups", "staff").put("password", "nt").put("disabled", false).put("replies", "")
                .put("device", false).put("logsInWith", "password").put("version", 1L));
        FakeUsers.GROUPS.put("staff", new JsonObject().put("name", "staff").put("vlan", "120").put("members", 1L)
                .put("version", 1L));
    }

    @AfterEach
    void mended() {
        FakeUsers.BROKEN.clear();
        FakeUsers.WITH_DIRECTORY.set(false);
    }

    private static String text(String html) {
        return html.replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&");
    }

    @Test
    void theStoresCannotBeRead() {
        Map<String, String> said = Map.of("", SILENT, "404 {}", "from before users through the API", "500 {}",
                "The RADIUS server answered 500.");
        said.forEach((answer, words) -> {
            FakeUsers.BROKEN.put("/users/stores", answer);
            for (String page : List.of("/users", "/users/devices", "/users/groups")) {
                String html = text(get(session("ada"), page));
                assertTrue(html.contains(words), page + " " + answer + ": " + html);
            }
        });
    }

    @Test
    void theStoreCannotBeRead() {
        Map<String, String> said = Map.of("", SILENT, "503 {\"error\":\"connection refused\"}",
                "The store staff does not answer: connection refused", "500 {\"error\":\"broken\"}",
                "The RADIUS server answered 500: broken");
        said.forEach((answer, words) -> {
            FakeUsers.BROKEN.put("/users/staff", answer);
            for (String page : List.of("/users", "/users?q=j", "/users?show=disabled", "/users/devices")) {
                String html = text(get(session("ada"), page));
                assertTrue(html.contains(words), page + " " + answer + ": " + html);
            }
        });
        FakeUsers.BROKEN.clear();
        FakeUsers.BROKEN.put("/users/groups/staff", "500 {\"error\":\"broken\"}");
        assertTrue(get(session("ada"), "/users/groups").contains("The RADIUS server answered 500: broken"));
        FakeUsers.BROKEN.put("/users/groups/staff", "");
        assertTrue(text(get(session("ada"), "/users/groups")).contains(SILENT));
        assertTrue(get(session("ada"), "/users").contains("j.meyer"), "the users are shown without their groups' settings");
    }

    @Test
    void aStoreThatFailsHalfwayIsNotShownAsAllOfIt() {
        for (int i = 0; i < 600; i++) {
            String n = "u-%03d".formatted(i);
            FakeUsers.USERS.put(n, new JsonObject().put("name", n).put("fullName", "").put("groups", "")
                    .put("password", "nt").put("disabled", true).put("device", false).put("version", 1L));
        }
        assertTrue(get(session("ada"), "/users?show=disabled").contains(">Disabled 600</a>"));
        FakeUsers.BROKEN.put("/users/staff?after", "503 {\"error\":\"gone away\"}");
        String page = get(session("ada"), "/users?show=disabled");
        assertTrue(page.contains("The store staff does not answer: gone away") && !page.contains(">Disabled 500</a>"), page);
    }

    private static String problemOf(String path) {
        String to = post(session("ada")).formParam("store", "staff").formParam("confirmPassword", "ada").formParam("name", "x")
                .when().post(path).then().statusCode(303).extract().header("Location");
        return URLDecoder.decode(to, StandardCharsets.UTF_8);
    }

    @Test
    void aUserNobodyCouldLookUpIsNotCalledGone() {
        List<String> users = List.of("/edit", "/password", "/disable", "/enable", "/delete");
        for (String action : users) {
            assertTrue(problemOf("/users/nobody" + action).contains("problem=No user nobody any more."), action);
        }
        FakeUsers.BROKEN.put("/users/staff/j.meyer", "");
        for (String action : users) {
            String to = problemOf("/users/j.meyer" + action);
            assertTrue(to.contains("problem=" + SILENT) && !to.contains("any more"), action + ": " + to);
        }
        FakeUsers.BROKEN.put("/users/staff/j.meyer", "503 {\"error\":\"connection refused\"}");
        assertTrue(problemOf("/users/j.meyer/edit").contains("The store does not answer: connection refused"));
        FakeUsers.BROKEN.put("/users/stores", "");
        assertTrue(problemOf("/users/j.meyer/edit").contains(SILENT), "not even the store is known");
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
    }

    @Test
    void aGroupNobodyCouldLookUpIsNotCalledGone() {
        assertTrue(problemOf("/users/groups/none/delete").contains("No group none any more."));
        FakeUsers.BROKEN.put("/users/groups/staff/staff", "");
        String to = problemOf("/users/groups/staff/delete");
        assertTrue(to.contains(SILENT) && !to.contains("any more"), to);
    }

    @Test
    void aWriteTheServersRefuseIsSaidOnItsForm() {
        for (Map.Entry<String, String> e : Map.of("409 {}", "exists already", "500 {}", "The RADIUS server answered 500.",
                "500 {\"error\":\"disk full\"}", "answered 500: disk full", "422 not json", "The RADIUS server refused it.",
                "503 {\"error\":\"down\"}", "The store does not answer: down").entrySet()) {
            FakeUsers.BROKEN.put("/users/staff", e.getKey());
            String html = text(post(session("ada")).formParam("store", "staff").formParam("name", "new.one")
                    .formParam("logsInWith", "password").formParam("passwordFrom", "generate").formParam("confirmPassword", "ada")
                    .when().post("/users/new").then().statusCode(200).extract().asString());
            assertTrue(html.contains(e.getValue()) && html.contains("new.one"), e + ": " + html);
        }
        assertFalse(FakeUsers.USERS.containsKey("new.one"));
    }

    @Test
    void theDirectoryDoesNotAnswer() {
        FakeUsers.WITH_DIRECTORY.set(true);
        FakeUsers.BROKEN.put("/users/directory/ad", "503 {\"error\":\"no controller\"}");
        assertTrue(get(session("ada"), "/users?store=ad").contains("The directory does not answer: no controller"));
        FakeUsers.BROKEN.put("/users/directory/ad", "500 {\"error\":\"broken\"}");
        assertTrue(get(session("ada"), "/users?store=ad").contains("The RADIUS server answered 500: broken"));
        FakeUsers.BROKEN.put("/users/directory/ad", "");
        assertTrue(text(get(session("ada"), "/users?store=ad")).contains(SILENT));
        String ada = session("ada");
        String to = URLDecoder.decode(post(ada).formParam("store", "ad").formParam("confirmPassword", "ada").when()
                .post("/users/nobody/block").then().statusCode(303).extract().header("Location"), StandardCharsets.UTF_8);
        assertTrue(to.contains("No user nobody to block here."), to);
    }

    @Test
    void anImportIsNotOfferedWhenNobodyKnowsWhoIsThere() {
        String csv = "name,full_name,groups\nj.meyer,Jonas,staff\nl.holm,Lars,staff\n"
                + "r.sand,Rita,staff\n";
        for (String path : List.of("/users/staff", "/users/groups/staff")) {
            FakeUsers.BROKEN.clear();
            FakeUsers.BROKEN.put(path, "");
            for (String step : List.of("check", "run")) {
                String html = text(imported(step, csv));
                assertTrue(html.contains(SILENT) && html.contains("l.holm") && !html.contains("rows to import"),
                        path + " " + step + ": " + html);
            }
        }
        assertTrue(FakeUsers.USER_WRITES.isEmpty());
        FakeUsers.BROKEN.clear();
        assertTrue(imported("run", "x".repeat(1024 * 1024 + 1)).contains("At most 1 MiB a file."));
        String done = imported("run", csv);
        assertTrue(done.contains("<b>2</b> added"), done);
    }

    /** A few names against a large store are asked for one by one, and one that cannot be asked stops it all. */
    @Test
    void aShortFileIsCheckedAgainstALargeStore() {
        for (int i = 0; i < 1100; i++) {
            String n = "z-%04d".formatted(i);
            FakeUsers.USERS.put(n, new JsonObject().put("name", n).put("fullName", "").put("groups", "")
                    .put("password", "nt").put("disabled", false).put("device", false).put("version", 1L));
        }
        String csv = "name,full_name,groups\nj.meyer,Jonas,staff\n";
        FakeUsers.BROKEN.put("/users/staff?after", ""); // it is not read whole for one name
        assertTrue(imported("check", csv).contains("already there"));
        FakeUsers.BROKEN.put("/users/staff/j.meyer", "503 {\"error\":\"gone away\"}");
        String html = imported("check", csv);
        assertTrue(html.contains("The store does not answer: gone away") && !html.contains("rows to import"), html);
    }

    private static String imported(String step, String csv) {
        return post(session("ada")).formParam("store", "staff").formParam("kind", "people").formParam("csv", csv)
                .formParam("confirmPassword", "ada").when().post("/users/import/" + step).then().statusCode(200).extract()
                .asString();
    }

    @Test
    void aUsersWords() {
        Users.User u = user("nt", "", false);
        assertEquals("password", u.logsInShort());
        assertEquals("ok", u.statusTone());
        assertEquals("", u.passwordSetText());
        assertEquals("certificate", user("none", "", false).logsInShort());
        assertTrue(user("none", "", false).passwordText().contains("certificate (EAP-TLS)"));
        assertEquals("password (PAP only)", user("bcrypt", "", false).logsInShort());
        assertTrue(user("bcrypt", "", false).passwordText().contains("bcrypt"));
        assertEquals("password, in cleartext", user("cleartext", "", false).logsInShort());
        assertTrue(user("cleartext", "", false).passwordText().contains("written by hand"));
        assertTrue(user("other", "", false).passwordText().contains("another hash"));
        java.time.LocalDate today = java.time.LocalDate.now(Times.zone());
        assertEquals("expired", user("nt", today.minusDays(1).toString(), false).status());
        assertEquals("expiring", user("nt", today.toString(), false).status(), "its last day still counts");
        assertEquals("warn", user("nt", today.plusDays(14).toString(), false).statusTone());
        assertEquals("active", user("nt", today.plusDays(15).toString(), false).status());
        assertEquals("disabled", user("nt", today.minusDays(1).toString(), true).status());
        assertEquals("active", user("nt", "31 Dec 2020", false).status(), "a date written by hand is not guessed at");
        assertFalse(user("nt", "31 Dec 2020", false).expired());
    }

    private static Users.User user(String password, String expiration, boolean disabled) {
        return new Users.User("a", "", List.of(), password, disabled, expiration, "", "", "", "", "", null, null, null, 1,
                false, "password");
    }

    @Test
    void aGroupsWords() {
        Users.Group none = new Users.Group("g", "", "", "", "", "", "", "", "", 0, 0);
        assertTrue(none.undefined() && none.rulesText().isEmpty() && none.sendsText().isEmpty());
        assertEquals("g · no VLAN", none.choiceText());
        Users.Group all = new Users.Group("g", "120", "Wk0800-1800", "1", "28800", "guests",
                "NAS-Port-Type == Virtual\nNAS-Identifier == vpn", "Filter-Id := x\nClass := y", "", 3, 2);
        assertFalse(all.undefined());
        assertEquals("g · VLAN 120 on some logins", all.choiceText());
        assertEquals("Wk0800-1800 · 1 device · 8 h sessions · only when NAS-Port-Type == Virtual, NAS-Identifier == vpn",
                all.rulesText());
        assertEquals("IP pool guests · 2 attributes", all.sendsText());
    }

    @Test
    void theServersProblemsAreSaidByTheFormsNames() {
        java.util.List<VirtualServerForm.Problem> p = new java.util.ArrayList<>();
        for (String f : List.of("fullName", "vlan", "loginTime", "simultaneousUse", "poolName", "expiration", "replies",
                "password", "groups", "elsewhere", "")) {
            p.add(new VirtualServerForm.Problem(f, "bad"));
        }
        p.add(new VirtualServerForm.Problem("sessionTimeout", "a number"));
        p.add(new VirtualServerForm.Problem("onlyWhen", "onlyWhen: expected an operator"));
        assertEquals("Full name: bad. VLAN: bad. Allowed hours: bad. Devices at once: bad. Address pool: bad. Expires: bad."
                + " Sent on accept: bad. Password: bad. Groups: bad. elsewhere: bad. bad. Session time: a time such as 8h,"
                + " 90m or 28800 (seconds). Only when: each line compares an attribute with a value, such as"
                + " NAS-Port-Type == Virtual.", Users.said(new Users.Outcome(-1, null, p, false, null)));
    }
}
