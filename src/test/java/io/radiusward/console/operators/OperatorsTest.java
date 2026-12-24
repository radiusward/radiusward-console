/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The Operators tab as an admin (ada) uses it. Each test makes its own operators, so tests don't meet. */
@QuarkusTest
class OperatorsTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordHashes hashes;

    @Inject
    AuditLog audit;

    @Inject
    Operators operators;

    /** A fresh operator whose password is its name. */
    private String operator(String role) {
        String name = "op" + NEXT.incrementAndGet();
        ((MemoryConsoleUsers) ClientProxy.unwrap(users))
                .create(new NewOperator(name, "Op " + name, role, hashes.rehash(name), false, null, "test"), Instant.now());
        return name;
    }

    /** Logs in and returns the session cookie; each login from its own address, so waits never get in the way. */
    private static String session(String name) {
        return TestForms.form()
                .header("X-Forwarded-For", "192.0.2." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name)
                .formParam("password", name)
                .redirects().follow(false)
                .when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static Response post(String session, String path, String... params) {
        var spec = TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false);
        for (int i = 0; i < params.length; i += 2) {
            spec = spec.formParam(params[i], params[i + 1]);
        }
        return spec.when().post(path);
    }

    private static String temporaryPassword(Response r) {
        Matcher m = Pattern.compile("id=\"temporary-password\" value=\"([^\"]+)\"").matcher(r.asString());
        assertTrue(m.find(), r.asString());
        return m.group(1);
    }

    private String lastSentenceAbout(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).findFirst().map(AuditEntry::sentence).orElse("");
    }

    @Test
    void onlyAdminsSeeAndOpenOperators() {
        String admin = session("ada");
        given().cookie(SessionTokens.COOKIE, admin).when().get("/").then().body(containsString("href=\"/team\""));
        given().cookie(SessionTokens.COOKIE, admin).when().get("/team").then().statusCode(200)
                .body(containsString("<h1>Team</h1>")).body(containsString("ada</a> <span class=\"muted\">(you)</span>"));
        String viewer = session("vera");
        given().cookie(SessionTokens.COOKIE, viewer).when().get("/").then().body(not(containsString("href=\"/team\"")));
        given().cookie(SessionTokens.COOKIE, viewer).when().get("/team").then().statusCode(403);
        post(session("otto"), "/team/vera/disable").then().statusCode(403);
    }

    @Test
    void addingShowsATemporaryPasswordOnceThatLeadsToTheNewPasswordPage() {
        String name = "new" + NEXT.incrementAndGet();
        Response added = post(session("ada"), "/team", "name", name, "fullName", "Jade Okafor", "role", "viewer");
        added.then().statusCode(200).body(containsString("Member added")).body(containsString("I've copied it"));
        String temporary = temporaryPassword(added);
        assertEquals("Added " + name + " to the team (viewer)", lastSentenceAbout(name));
        TestForms.form().formParam("name", name).formParam("password", temporary).redirects().follow(false)
                .when().post("/login").then().header("Location", endsWith("/login/new-password"));
        given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/team").then()
                .body(containsString(">" + name + "</a>")).body(containsString("<span class=\"dot\"></span>new"));
    }

    @Test
    void addingRefusesTakenAndBadNamesWithAReason() {
        String admin = session("ada");
        post(admin, "/team", "name", "otto", "role", "viewer").then().statusCode(200).body(containsString("is taken"));
        post(admin, "/team", "name", "Bad Name", "role", "viewer").then().body(containsString("lower case"));
        post(admin, "/team", "name", "fine", "role", "root").then().body(containsString("viewer, operator or admin"));
    }

    @Test
    void aDangerousActionAsksForThePasswordThenNotAgainForFiveMinutes() {
        String target = operator("viewer");
        String other = operator("viewer");
        String admin = session("ada");
        post(admin, "/team/" + target + "/disable").then().statusCode(200).body(containsString("Confirm it's you"));
        assertTrue(users.find(target).orElseThrow().active(), "nothing happened yet");
        post(admin, "/team/" + target + "/disable", "password", "wrong").then().body(containsString("not right"));
        post(admin, "/team/" + target + "/disable", "password", "ada").then().statusCode(303)
                .header("Location", endsWith("selected=" + target + "&done=disable"));
        assertEquals(Account.Status.DISABLED, users.find(target).orElseThrow().status());
        assertTrue(lastSentenceAbout(target).startsWith("Disabled " + target));
        post(admin, "/team/" + other + "/disable").then().statusCode(303);
        assertEquals(Account.Status.DISABLED, users.find(other).orElseThrow().status(), "confirmed a moment ago");
        given().cookie(SessionTokens.COOKIE, admin).when().get("/team/" + other + "/confirm/delete")
                .then().body(containsString("Are you sure?")).body(not(containsString("name=\"password\"")));
    }

    @Test
    void grantingAdminAsksForThePasswordButANameChangeDoesNot() {
        String target = operator("viewer");
        String admin = session("ada");
        post(admin, "/team/" + target, "fullName", "New Name", "role", "viewer").then().statusCode(303);
        assertEquals("New Name", users.find(target).orElseThrow().fullName());
        post(admin, "/team/" + target, "fullName", "New Name", "role", "admin").then().body(containsString("Confirm it's you"));
        assertEquals("viewer", users.find(target).orElseThrow().role());
        post(admin, "/team/" + target, "fullName", "New Name", "role", "admin", "password", "ada").then().statusCode(303);
        assertEquals("admin", users.find(target).orElseThrow().role());
        assertEquals("Changed " + target + ": role viewer → admin", lastSentenceAbout(target));
    }

    @Test
    void nobodyChangesTheirOwnRow() {
        String admin = session("ada");
        post(admin, "/team/ada", "fullName", "x", "role", "viewer", "password", "ada").then().body(containsString("your own row"));
        post(admin, "/team/ada/delete", "password", "ada").then().body(containsString("your own row"));
        assertTrue(users.find("ada").orElseThrow().active());
        assertEquals("admin", users.find("ada").orElseThrow().role());
    }

    @Test
    void twoAdminsRemovingEachOtherAtOnceLeaveOne() throws Exception {
        String a = operator("admin");
        String b = operator("admin");
        // only a and b are active admins during the test; the others step aside
        MemoryConsoleUsers memory = (MemoryConsoleUsers) ClientProxy.unwrap(users);
        List<String> others = users.list().stream()
                .filter(x -> x.active() && x.role().equals("admin") && !x.name().equals(a) && !x.name().equals(b))
                .map(Account::name).toList();
        others.forEach(o -> memory.setStatus(o, Account.Status.DISABLED));
        try {
            Instant now = Instant.now();
            Operators.Actor actorA = new Operators.Actor(a, "x", null, now);
            Operators.Actor actorB = new Operators.Actor(b, "y", null, now);
            var pool = Executors.newFixedThreadPool(2);
            List<Future<Boolean>> results = pool.invokeAll(List.<Callable<Boolean>>of(
                    () -> attempt(() -> operators.disable(actorA, b, now)),
                    () -> attempt(() -> operators.disable(actorB, a, now))));
            pool.shutdown();
            int done = (results.get(0).get() ? 1 : 0) + (results.get(1).get() ? 1 : 0);
            assertEquals(1, done);
            assertEquals(1, users.countActiveAdmins());
        } finally {
            others.forEach(o -> memory.setStatus(o, Account.Status.ACTIVE));
        }
    }

    private static boolean attempt(Runnable r) {
        try {
            r.run();
            return true;
        } catch (Operators.Refused e) {
            return false;
        }
    }

    @Test
    void resettingAPasswordEndsTheirSessionsAndShowsTheNewOneOnce() {
        String target = operator("operator");
        String theirs = session(target);
        given().cookie(SessionTokens.COOKIE, theirs).when().get("/").then().statusCode(200);
        Response reset = post(session("ada"), "/team/" + target + "/reset-password", "password", "ada");
        reset.then().statusCode(200).body(containsString("Password reset"));
        String temporary = temporaryPassword(reset);
        given().cookie(SessionTokens.COOKIE, theirs).redirects().follow(false).when().get("/").then().statusCode(302);
        assertTrue(users.find(target).orElseThrow().passwordTemporary());
        assertTrue(PasswordHashes.matches(temporary, users.find(target).orElseThrow().passwordHash()));
        assertTrue(lastSentenceAbout(target).startsWith("Reset the password of " + target + " (1 session ended)"));
    }

    @Test
    void theListSaysWhatEachRoleMayChangeAndWhatEveryStatusMeans() {
        String admin = session("ada");
        String team = given().cookie(SessionTokens.COOKIE, admin).when().get("/team").asString();
        assertTrue(team.contains("<b>admin</b> also changes\n        virtual servers, NAS clients, certificates, realms and pools")
                && team.contains("<b>operator</b> also ends and changes sessions (Disconnect, CoA)")
                && team.contains("<b>locked</b>") && team.contains("<b>disabled</b>") && team.contains("<b>deleted</b>")
                && team.contains("<th>One-time code</th>") && team.contains("<div class=\"nas-scroll\"><table>")
                && !team.contains("can't log in while"), "roles, statuses, the code column, no sign-on warnings: " + team);
        String target = operator("viewer");
        String panel = given().cookie(SessionTokens.COOKIE, admin).when().get("/team?selected=" + target).asString();
        assertTrue(panel.contains("Applies at their next page."), panel);
        post(admin, "/team/" + target + "/delete", "password", "ada").then().statusCode(303);
        String deleted = given().cookie(SessionTokens.COOKIE, admin).when()
                .get("/team?status=deleted&selected=" + target + "&done=delete").asString();
        assertTrue(deleted.contains("Deleted; can be restored until") && !deleted.contains("notice ok"),
                "one notice, not a green and a red saying the same: " + deleted);
        assertTrue(deleted.contains(">All deleted <span"), "the first tab says what it counts");
    }

    @Test
    void aDeletedOperatorIsHiddenRestorableAndPurgedAfterThirtyDays() {
        String target = operator("viewer");
        String admin = session("ada");
        post(admin, "/team/" + target + "/delete", "password", "ada").then().statusCode(303);
        given().cookie(SessionTokens.COOKIE, admin).when().get("/team").then().body(not(containsString(">" + target + "</a>")));
        given().cookie(SessionTokens.COOKIE, admin).when().get("/team?status=deleted").then().body(containsString(">" + target + "</a>"));
        post(admin, "/team", "name", target, "role", "viewer").then().body(containsString("belongs to a deleted team member"));
        post(admin, "/team/" + target + "/restore").then().statusCode(303);
        assertTrue(users.find(target).orElseThrow().active());

        Instant longAgo = Instant.now().minus(Duration.ofDays(31));
        operators.delete(new Operators.Actor("ada", "x", null, longAgo), target, longAgo);
        assertEquals(List.of(target), operators.purge(Instant.now()).stream().filter(target::equals).toList());
        assertFalse(users.find(target).isPresent());
        assertEquals("Purged " + target + ", deleted more than 30 days ago", lastSentenceAbout(target));
    }

    @Test
    void anAdminSeesAnOperatorsSessionsAndEndsThemOneByOneOrAll() {
        String target = operator("operator");
        String laptop = session(target);
        String phone = session(target);
        String admin = session("ada");
        String panel = given().cookie(SessionTokens.COOKIE, admin).when().get("/team?selected=" + target).asString();
        Matcher ids = Pattern.compile("/team/" + target + "/sessions/([0-9a-f]{16})/end").matcher(panel);
        assertTrue(ids.find(), panel);
        post(admin, "/team/" + target + "/sessions/" + ids.group(1) + "/end").then().statusCode(303);
        assertEquals(1, operators.sessionsOf(target, Instant.now()).size());
        post(admin, "/team/" + target + "/logout-everywhere", "password", "ada").then().statusCode(303);
        assertEquals(0, operators.sessionsOf(target, Instant.now()).size());
        for (String s : List.of(laptop, phone)) {
            given().cookie(SessionTokens.COOKIE, s).redirects().follow(false).when().get("/").then().statusCode(302);
        }
    }

    @Test
    void aLockedOperatorIsUnlockedAndCanLogInAgain() {
        String target = operator("viewer");
        for (int i = 0; i < 5; i++) {
            TestForms.form().header("X-Forwarded-For", "203.0.113." + (100 + NEXT.incrementAndGet() % 100))
                    .formParam("name", target).formParam("password", "wrong").redirects().follow(false).when().post("/login");
        }
        String admin = session("ada");
        given().cookie(SessionTokens.COOKIE, admin).when().get("/team?selected=" + target).then().body(containsString("Unlock now"));
        post(admin, "/team/" + target + "/unlock").then().statusCode(303);
        assertTrue(session(target) != null, "logs in again");
        assertEquals("Unlocked " + target, audit.recent(50).stream().filter(e -> target.equals(e.objectId()))
                .filter(e -> e.sentence().startsWith("Unlocked")).findFirst().orElseThrow().sentence());
    }

    @Test
    void htmxRequestsCarryTheTokenInAHeaderAndWithoutItAreRefused() {
        String target = operator("viewer");
        String admin = session("ada");
        given().cookie(SessionTokens.COOKIE, admin).cookie("csrf-token", "MDEyMzQ1Njc4OWFiY2RlZg")
                .header("X-CSRF-TOKEN", "MDEyMzQ1Njc4OWFiY2RlZg").header("HX-Request", "true")
                .contentType("application/x-www-form-urlencoded").formParam("fullName", "Via htmx").formParam("role", "viewer")
                .redirects().follow(false).when().post("/team/" + target).then().statusCode(303);
        assertEquals("Via htmx", users.find(target).orElseThrow().fullName());
        given().cookie(SessionTokens.COOKIE, admin).formParam("fullName", "No token").formParam("role", "viewer")
                .redirects().follow(false).when().post("/team/" + target).then().statusCode(400);
    }

    @Test
    void eachRoleTabCountsWhatItWouldListWithTheChosenStatus() {
        String ada = session("ada");
        String name = "off" + NEXT.incrementAndGet();
        post(ada, "/team", "name", name, "fullName", "Count Check", "role", "viewer").then().statusCode(200);
        post(ada, "/team/" + name + "/disable").then().statusCode(200);
        for (String status : List.of("", "active", "disabled", "locked")) {
            for (String[] tab : new String[][] {{"", "All"}, {"admin", "Admins"}, {"operator", "Operators"}, {"viewer", "Viewers"}}) {
                String counted = given().cookie(SessionTokens.COOKIE, ada).when().get("/team?status=" + status).then()
                        .extract().asString();
                String label = tab[0].isEmpty() && !status.isEmpty() ? "All " + status : tab[1]; // "All disabled"
                Matcher badge = Pattern.compile(">" + label + " <span class=\"count\" aria-label=\"(\\d+) [a-z ]+\">").matcher(counted);
                assertTrue(badge.find(), "a count badge on the tab " + tab[0] + " for status " + status);
                String listed = given().cookie(SessionTokens.COOKIE, ada).when().get("/team?role=" + tab[0] + "&status=" + status)
                        .then().extract().asString();
                int rows = listed.split("<tr", -1).length - 2 - (listed.contains("No team members match.") ? 1 : 0);
                assertEquals(rows, Integer.parseInt(badge.group(1)), "tab " + tab[0] + ", status " + status + ": the count is what the tab lists");
            }
        }
        String disabled = given().cookie(SessionTokens.COOKIE, ada).when().get("/team?status=disabled").then().extract().asString();
        assertTrue(disabled.contains("aria-label=\"0 admins\""), "no disabled admins in the test data");
    }

    @Test
    void theOldOperatorsLinksLeadToTheTeamPage() {
        given().redirects().follow(false).when().get("/operators?role=admin&selected=ada").then().statusCode(301)
                .header("Location", endsWith("/team?role=admin&selected=ada"));
        given().redirects().follow(false).when().get("/operators").then().statusCode(301).header("Location", endsWith("/team"));
        given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/team").then().statusCode(200)
                .body(containsString("<h1>Team</h1>")).body(containsString("+ Add member"));
        given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/team").then().statusCode(403);
    }

    @Test
    void aTemporaryPasswordPastItsTimeShowsAsExpiredUntilAnAdminResetsIt() {
        String target = operator("viewer");
        Instant now = Instant.now();
        users.setPassword(target, hashes.rehash("temp-" + target), true, now.minus(Duration.ofHours(1)), now.minus(Duration.ofDays(8)));
        String ada = session("ada");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team").then()
                .body(containsString(">" + target + "</a>"))
                .body(containsString("<b>expired</b>: the temporary password is too old, reset it"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?status=expired").then()
                .body(containsString(">" + target + "</a>")).body(containsString("<span class=\"dot\"></span>expired</span>"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?status=new").then().body(not(containsString(">" + target + "</a>")));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?selected=" + target).then()
                .body(containsString("they can't sign in; reset the password to make a new one"));

        post(ada, "/team/" + target + "/reset-password", "password", "ada");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?status=expired").then().body(not(containsString(">" + target + "</a>")));
        assertTrue(users.find(target).orElseThrow().passwordExpiresAt().isAfter(Instant.now().plus(Duration.ofDays(6))), "a fresh 7-day one");
        assertEquals("new", OperatorsResource.status(users.find(target).orElseThrow(), Instant.now())[0],
                "never set a password of their own, so new again, not expired");
    }

    @Test
    void anAdminSetsChangesAndRemovesAnEmailAddressAndTheAuditLogSaysSo() {
        String ada = session("ada");
        String name = "mail" + NEXT.incrementAndGet();
        post(ada, "/team", "name", name, "fullName", "Mae Ling", "role", "viewer", "email", "not-an-address")
                .then().body(containsString("That is not an e-mail address")).body(containsString("value=\"not-an-address\""));
        post(ada, "/team", "name", name, "fullName", "Mae Ling", "role", "viewer", "email", " mae@example.org ")
                .then().statusCode(200).body(containsString("I've copied it"));
        assertEquals("mae@example.org", users.email(name).orElseThrow());
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?selected=" + name).then()
                .body(containsString("<dt>E-mail</dt><dd>mae@example.org</dd>"));

        post(ada, "/team/" + name, "fullName", "Mae Ling", "role", "viewer", "email", "mae.ling@example.org").then().statusCode(303);
        assertEquals("mae.ling@example.org", users.email(name).orElseThrow());
        assertEquals("Changed " + name + ": e-mail address mae.ling@example.org", lastSentenceAbout(name));
        AuditEntry changed = audit.recent(50).stream().filter(e -> name.equals(e.objectId())).findFirst().orElseThrow();
        assertEquals("mae@example.org", changed.details().get("e-mailBefore"));

        post(ada, "/team/" + name, "fullName", "Mae Ling", "role", "viewer", "email", "").then().statusCode(303);
        assertTrue(users.email(name).isEmpty());
        assertEquals("Changed " + name + ": e-mail address removed", lastSentenceAbout(name));

        post(ada, "/team/" + name, "fullName", "Mae L", "role", "viewer").then().statusCode(303);
        assertTrue(users.email(name).isEmpty(), "a form without the field leaves the address alone");
    }

    @Test
    void linksOnTheTeamPageCarryOnlyTheFiltersThatAreSet() {
        String ada = session("ada");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team").then()
                .body(containsString("<a href=\"/team?selected=otto\">otto</a>"))
                .body(containsString("<a href=\"/team\" aria-current=\"true\">All "))
                .body(containsString("<a href=\"/team?role=admin\">Admins "))
                .body(not(containsString("role=&")))
                .body(not(containsString("status=\"")))
                .body(not(containsString("name=\"role\" value=\"\"")));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/team?role=operator&status=active").then()
                .body(containsString("<a href=\"/team?selected=otto&amp;role=operator&amp;status=active\">otto</a>"))
                .body(containsString("<a href=\"/team?status=active\">All "))
                .body(containsString("<input type=\"hidden\" name=\"role\" value=\"operator\">"));
    }
}
