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
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The access points behind a catch-all on a virtual server's NAS clients tab (the servers' ADR 0077), against a
 * stand-in for {@code /nas-clients/{name}/devices}: listed with their state, guests and the secret each sends during a
 * rotation, filtered and searched; registered, blocked, unblocked, renamed, removed and imported by an admin, each in
 * the audit log; refused where the servers or the console refuse.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class AccessPointsPageTest {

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

    private static RequestSpecification post(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1));
    }

    /** A page reached by a redirect: its query encoded already, sent as it is. */
    private static String redirected(String session, String path) {
        return given().urlEncodingEnabled(false).cookie(SessionTokens.COOKIE, session).when().get(path).then()
                .statusCode(200).extract().asString();
    }

    /** A redirect's path and query, without the host it names. */
    private static String path(String location) {
        java.net.URI u = java.net.URI.create(location);
        return u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
    }

    private static String lastCall() {
        return FakeServerApi.DEVICE_CALLS.getLast();
    }

    private List<AuditEntry> accessPointEntries() {
        return audit.recent(500).stream().filter(e -> "access point".equals(e.objectType())).toList();
    }

    @Test
    void theAccessPointsAreListedWithTheirStateGuestsAndSecretAndViewersOnlyRead() {
        String vera = get(session("vera"), "/vservers/harbour/nas");
        assertTrue(vera.contains("<h2 id=\"ap-hotel\">Access points</h2>") && vera.contains("behind <span class=\"mono\">hotel"),
                "a card for the entry that tells its APs apart by MAC: " + vera);
        assertTrue(vera.contains(">All 5</a>") && vera.contains(">Registered 3</a>") && vera.contains(">New 1</a>")
                && vera.contains(">Silent 1</a>") && vera.contains(">Blocked 1</a>"), "the filters with their counts");
        assertTrue(vera.contains("<td><span class=\"mono u-nowrap\">a4:83:e7:00:11:22</span><div class=\"cert-sub nas-under\">lobby-ap-1</div></td>")
                && vera.contains("<td class=\"col-fold\">lobby-ap-1</td>") && vera.contains("<td class=\"num col-fold\">214</td>")
                && vera.contains("<div class=\"note nas-under\">214 guests</div>"),
                "a registered AP with its guests, both folding under the others when narrow: " + vera);
        assertTrue(vera.contains("<span class=\"badge warn\">previous</span>")
                && vera.contains("<span class=\"badge ok\">new</span>")
                && vera.contains("<b>1</b> access point already send the new secret, <b>1</b> still the previous one"),
                "during the rotation: which secret each sends");
        assertTrue(vera.contains("<span class=\"badge bad\">silent · 5 days ago</span>")
                && vera.contains("<span class=\"badge bad\">blocked</span><div class=\"note\">40 refused</div>")
                && vera.contains("<span class=\"badge warn\">previous secret</span>"),
                "the blocked AP, silent, and what was refused");
        assertTrue(vera.contains("<span class=\"muted\">never heard from</span>"), "terrace-ap, registered, not yet seen");
        assertTrue(vera.contains("<span class=\"badge warn\">new ones answered and listed</span>"),
                "the catch-all answers new APs");
        assertFalse(vera.contains("/access-points/hotel/") || vera.contains("Import access points"),
                "a viewer reads only");
        assertFalse(get(session("vera"), "/vservers/default/nas").contains("Access points</h2>"),
                "default has no entry that tells APs apart by MAC");
    }

    @Test
    void anAdminHasTheActionsOfEachStateAndTheFiltersAskTheServers() {
        String ada = get(session("ada"), "/vservers/harbour/nas");
        assertTrue(ada.contains("/access-points/hotel/dca6329e11fe/register") && ada.contains("/access-points/hotel/dca6329e11fe/block"),
                "a new AP: register or block");
        assertTrue(ada.contains("/access-points/hotel/a483e7001122/rename") && ada.contains("/access-points/hotel/a483e7001122/block")
                && ada.contains("/access-points/hotel/a483e7001122/remove"), "a registered AP: rename, block, remove");
        assertTrue(ada.contains("/access-points/hotel/b827eb5c02aa/unblock") && !ada.contains("/access-points/hotel/b827eb5c02aa/block\""),
                "a blocked AP: unblock, not block again");
        assertTrue(ada.contains("aria-label=\"Register access point dc:a6:32:9e:11:fe\"")
                && ada.contains("data-confirm=\"Block dc:a6:32:9e:11:fe?"), "named for screen readers, blocking confirmed");
        assertTrue(ada.contains("Import access points…"));

        String filtered = get(session("ada"), "/vservers/harbour/nas?aps=new&apq=dc-a6");
        assertTrue(lastCall().startsWith("GET hotel ") && lastCall().contains("state=new") && lastCall().contains("q=dc-a6"),
                "the state and the search go to the servers: " + lastCall());
        assertTrue(filtered.contains("aria-current=\"true\">New 1</a>") && filtered.contains("value=\"dc-a6\""), filtered);
        assertTrue(filtered.contains("dc:a6:32:9e:11:fe") && !filtered.contains("<td>lobby-ap-1</td>"), "new ones only");
        get(session("ada"), "/vservers/harbour/nas?aps=everything");
        assertFalse(lastCall().contains("state="), "an unknown state is no filter: " + lastCall());
        String none = get(session("ada"), "/vservers/harbour/nas?aps=silent");
        assertTrue(none.contains("b8:27:eb:5c:02:aa") && !none.contains("<td class=\"mono\">a4:83:e7:00:11:22</td>"),
                "silent: the blocked one");
    }

    @Test
    void registeringBlockingUnblockingRenamingAndRemovingGoToTheServersAndTheAuditLog() {
        String ada = session("ada");
        post(ada).formParam("apName", " reception-ap ").when()
                .post("/vservers/harbour/nas/access-points/hotel/dca6329e11fe/register").then().statusCode(303)
                .header("Location", containsString("/vservers/harbour/nas?ap=registered#access-points"));
        assertEquals("PUT hotel dca6329e11fe {\"name\":\"reception-ap\",\"state\":\"registered\"}", lastCall());
        assertTrue(get(ada, "/vservers/harbour/nas?ap=registered").contains("Registered. The servers answer it"));

        post(ada).formParam("apName", "lobby-ap-1").when()
                .post("/vservers/harbour/nas/access-points/hotel/a483e7001122/block").then().statusCode(303);
        assertEquals("PUT hotel a483e7001122 {\"name\":\"lobby-ap-1\",\"state\":\"blocked\"}", lastCall(),
                "blocked under its name, kept");
        post(ada).formParam("apName", "old-ap").when()
                .post("/vservers/harbour/nas/access-points/hotel/b827eb5c02aa/unblock").then().statusCode(303);
        assertEquals("PUT hotel b827eb5c02aa {\"name\":\"old-ap\",\"state\":\"registered\"}", lastCall());
        post(ada).formParam("apName", "cafe-ap-2").when()
                .post("/vservers/harbour/nas/access-points/hotel/f09fc2417a03/rename").then().statusCode(303);
        assertEquals("PUT hotel f09fc2417a03 {\"name\":\"cafe-ap-2\",\"state\":\"registered\"}", lastCall());
        post(ada).when().post("/vservers/harbour/nas/access-points/hotel/a483e7001122/remove").then().statusCode(303)
                .header("Location", containsString("ap=removed"));
        assertTrue(lastCall().startsWith("DELETE hotel a483e7001122"), lastCall());

        List<String> sentences = accessPointEntries().stream().map(AuditEntry::sentence).toList();
        assertTrue(sentences.contains("Registered access point dc:a6:32:9e:11:fe as reception-ap behind hotel")
                && sentences.contains("Blocked access point a4:83:e7:00:11:22 behind hotel")
                && sentences.contains("Unblocked access point b8:27:eb:5c:02:aa behind hotel")
                && sentences.contains("Renamed access point f0:9f:c2:41:7a:03 to cafe-ap-2 behind hotel")
                && sentences.contains("Removed access point a4:83:e7:00:11:22 from the register of hotel"),
                sentences.toString());
        assertTrue(accessPointEntries().stream().allMatch(e -> "harbour".equals(e.vserver())));
    }

    @Test
    void anImportIsCheckedLineByLineAndSentAsOneWrite() {
        String ada = session("ada");
        post(ada).formParam("csv", "mac,name,state\nA4-83-E7-00-11-22,lobby-ap-1\nf0:9f:c2:41:7a:03,cafe-ap,blocked\n\n")
                .when().post("/vservers/harbour/nas/access-points/hotel/import").then().statusCode(303)
                .header("Location", containsString("ap=imported"));
        assertEquals("POST hotel {\"devices\":{\"a483e7001122\":{\"name\":\"lobby-ap-1\",\"state\":\"registered\"},"
                + "\"f09fc2417a03\":{\"name\":\"cafe-ap\",\"state\":\"blocked\"}}}", lastCall(), "the header skipped");
        assertTrue(accessPointEntries().stream()
                .anyMatch(e -> e.sentence().equals("Imported 2 access points behind hotel (1 blocked)")));

        int calls = FakeServerApi.DEVICE_CALLS.size();
        String refused = post(ada).formParam("csv", "nope,x\na483e7001122,a,gone\na483e7001122\na483e7001122,b")
                .when().post("/vservers/harbour/nas/access-points/hotel/import").then().statusCode(303)
                .extract().header("Location");
        assertEquals(calls, FakeServerApi.DEVICE_CALLS.size(), "a wrong line: nothing sent");
        String page = redirected(ada, path(refused));
        assertTrue(page.contains("Nothing imported. line 1: nope is no MAC address; line 2: the state is registered or"
                + " blocked; line 4: a4:83:e7:00:11:22 twice."), page);
        String empty = post(ada).formParam("csv", "  \n").when().post("/vservers/harbour/nas/access-points/hotel/import")
                .then().statusCode(303).extract().header("Location");
        assertTrue(redirected(ada, path(empty)).contains("Nothing to import"));
    }

    @Test
    void theServersRefusalsAreShownAndOnlyAdminsWriteToTheirOwnEntries() {
        String ada = session("ada");
        String refused = post(ada).formParam("apName", "refused-name").when()
                .post("/vservers/harbour/nas/access-points/hotel/dca6329e11fe/register").then().statusCode(303)
                .extract().header("Location");
        assertTrue(redirected(ada, path(refused))
                .contains("A name of at most 64 characters, without control characters."), "the servers' words");
        String gone = post(ada).when().post("/vservers/harbour/nas/access-points/hotel/ffffffffffff/remove").then()
                .statusCode(303).extract().header("Location");
        assertTrue(redirected(ada, path(gone)).contains("No such device registered or blocked."));
        String tooLong = post(ada).formParam("apName", "x".repeat(65)).when()
                .post("/vservers/harbour/nas/access-points/hotel/dca6329e11fe/register").then().statusCode(303)
                .extract().header("Location");
        assertTrue(redirected(ada, path(tooLong)).contains("A name of at most 64 characters."),
                "refused before it is sent");

        post(ada).when().post("/vservers/harbour/nas/access-points/core/a483e7001122/remove").then().statusCode(404);
        post(ada).when().post("/vservers/default/nas/access-points/hotel/a483e7001122/remove").then().statusCode(404);
        post(session("vera")).when().post("/vservers/harbour/nas/access-points/hotel/a483e7001122/remove").then()
                .statusCode(403);
    }
}
