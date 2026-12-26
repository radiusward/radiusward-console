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
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Virtual servers New, Created, Edit, closing an old port and Delete (VS2), against a stand-in for the RADIUS servers'
 * write API: what is sent, what the pages show of each answer, the secret once, step-up, and the audit log.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class VirtualServerWritesPageTest {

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

    /** A form post from an address of its own: wrong passwords on purpose must not slow other tests' right ones. */
    private static RequestSpecification post(String session) {
        return postWithoutUdp(session).formParam("udp", "on"); // RADIUS over UDP ticked, as the form opens
    }

    private static RequestSpecification postWithoutUdp(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1));
    }

    private static String lastWrite() {
        return FakeServerApi.WRITES.getLast();
    }

    private List<AuditEntry> auditOf(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).toList();
    }

    @Test
    void onlyAdminsMayWriteAndTheFormSuggestsTheNextFreePorts() {
        for (String who : List.of("vera", "otto")) {
            given().cookie(SessionTokens.COOKIE, session(who)).when().get("/vservers/new").then().statusCode(403);
            post(session(who)).formParam("name", "x").when().post("/vservers/new").then().statusCode(403);
        }
        String form = get(session("ada"), "/vservers/new");
        assertTrue(form.contains("name=\"authPort\" type=\"number\" min=\"1\" max=\"65535\" value=\"21822\"")
                && form.contains("value=\"21823\""), "21812/21813 are harbour's: " + form);
        assertTrue(!form.contains("style="), "no inline styles (CSP)");
        assertTrue(form.contains("name=\"radsecPort\" type=\"number\" min=\"1\" max=\"65535\" value=\"21824\"")
                && form.contains("value=\"21828\"") && form.contains("value=\"21829\""),
                "every transport pre-filled with a free port of the same block: " + form);
        assertTrue(form.contains("data-enables=\"dtlsPort\">") && !form.contains("data-enables=\"dtlsPort\" checked"),
                "pre-filled but not ticked");
        assertTrue(form.contains("default's users can log in on it") && !form.contains("Nothing is shared"),
                "the new one shares default's authentication: " + form);
        assertTrue(form.contains("add each one on the NAS clients tab after creating")
                && !form.contains("configuration file with"), "individual NAS clients are added in the console");
        assertTrue(form.contains("data-enabled-by=\"nasMode=catch-all\"") && form.contains("Identify each AP by"));
        assertTrue(form.contains("the same address as the virtual server default"));
    }

    @Test
    void aNewOneWithIndividualNasClientsIsCreatedAndRecorded() {
        String ada = session("ada");
        int before = FakeServerApi.WRITES.size();
        post(ada).formParam("name", "staff-vpn").formParam("authPort", "21832").formParam("accountingPort", "21833")
                .formParam("tacacsPlainPort", "21838") // pre-filled but not ticked: not sent
                .formParam("nasMode", "individual").formParam("catchAllAddress", "10.0.0.0/8") // not a catch-all
                .when().post("/vservers/new").then().statusCode(303)
                .header("Location", containsString("/vservers/staff-vpn/created"));
        assertEquals(before + 1, FakeServerApi.WRITES.size());
        assertEquals("POST /virtual-servers null {\"name\":\"staff-vpn\",\"settings\":{\"accounting.port\":\"21833\","
                + "\"auth.port\":\"21832\"}}", lastWrite());
        String created = get(ada, "/vservers/staff-vpn/created");
        assertTrue(created.contains("choose them on its <a href=\"/vservers/staff-vpn/auth\">Authentication tab</a>")
                && !created.contains("a later step of the console"), "where settings of its own are chosen now");
        assertTrue(created.contains("staff-vpn is ready") && !created.contains("id=\"vs-secret\""), "no catch-all, no secret: " + created);
        assertTrue(created.contains("Listening, but no device can use it yet") && created.contains("RADIUS over UDP")
                && created.contains("href=\"/vservers/staff-vpn/nas/new\""), "what to do after Create: " + created);
        assertTrue(created.contains("allow udp &lt;NAS clients&#39; addresses&gt; → every RADIUS server : 21832,21833")
                || created.contains("allow udp &lt;NAS clients' addresses&gt; → every RADIUS server : 21832,21833"),
                created);
        AuditEntry e = auditOf("staff-vpn").getFirst();
        assertEquals("Created virtual server staff-vpn (UDP 21832/21833)", e.sentence());
        assertEquals(AuditEntry.Kind.CHANGE, e.kind());
        assertEquals("staff-vpn", e.vserver());
        assertEquals("21833", e.details().get("accounting.port"));
    }

    @Test
    void aCatchAllMayRefuseTheAccessPointsNotRegisteredWhenItKnowsThemByMac() {
        String ada = session("ada");
        post(ada).formParam("name", "jetty").formParam("authPort", "21862").formParam("accountingPort", "21863")
                .formParam("nasMode", "catch-all").formParam("catchAllAddress", "198.51.100.16/28")
                .formParam("catchAllIdentity", "called-station-id").formParam("catchAllUnknown", "refuse")
                .when().post("/vservers/new").then().statusCode(303);
        assertTrue(lastWrite().contains("\"catch-all.unknown\":\"refuse\""), lastWrite());
        String byName = post(ada).formParam("name", "slip").formParam("authPort", "21872").formParam("accountingPort", "21873")
                .formParam("nasMode", "catch-all").formParam("catchAllAddress", "198.51.100.32/28")
                .formParam("catchAllIdentity", "nas-identifier").formParam("catchAllUnknown", "refuse")
                .when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(byName.contains("only APs told apart by their MAC can be registered"), "refused with the identity: " + byName);
        String nas = get(ada, "/vservers/jetty/nas");
        assertTrue(nas.contains("<dt>APs not registered</dt>") && nas.contains("<span class=\"badge ok\">refused</span>"),
                "the catch-all says so: " + nas);
        assertTrue(get(ada, "/vservers/jetty/edit").contains("<option value=\"refuse\" selected>"), "kept by Edit");
    }

    @Test
    void aCatchAllsSecretIsShownOnceAndNeverRecorded() {
        String ada = session("ada");
        post(ada).formParam("name", "lounge").formParam("authPort", "21842").formParam("accountingPort", "21843")
                .formParam("nasMode", "catch-all").formParam("catchAllAddress", "198.51.100.0/28")
                .formParam("catchAllIdentity", "called-station-id")
                .when().post("/vservers/new").then().statusCode(303);
        assertTrue(lastWrite().contains("\"catch-all.address\":\"198.51.100.0/28\"")
                && lastWrite().contains("\"catch-all.identity\":\"called-station-id\""), lastWrite());
        assertFalse(lastWrite().contains("catch-all.unknown"), "answering new APs is the default: not stored");
        Response first = given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/lounge/created");
        assertEquals(200, first.statusCode());
        assertEquals("no-store", first.header("Cache-Control"));
        assertTrue(first.asString().contains("value=\"" + FakeServerApi.SECRET + "\"") && first.asString().contains("shown once"));
        assertTrue(first.asString().contains("--secret &#39;" + FakeServerApi.SECRET + "&#39;")
                || first.asString().contains("--secret '" + FakeServerApi.SECRET + "'"), "the test command with its secret");
        assertTrue(first.asString().contains("from 198.51.100.0/28") || first.asString().contains("198.51.100.0/28 → every"));
        String again = get(ada, "/vservers/lounge/created");
        assertFalse(again.contains(FakeServerApi.SECRET), "shown once only");
        assertTrue(again.contains("not again"));
        assertFalse(get(session("ada"), "/vservers/lounge/created").contains(FakeServerApi.SECRET), "nor in another session");
        AuditEntry e = auditOf("lounge").getFirst();
        assertEquals("made", e.details().get("catch-all secret"));
        assertFalse(e.details().toString().contains(FakeServerApi.SECRET) || e.sentence().contains(FakeServerApi.SECRET));
    }

    @Test
    void theFormAndTheServerRefuseWhereTheProblemIs() {
        String ada = session("ada");
        int before = FakeServerApi.WRITES.size();
        String page = post(ada).formParam("name", "Bad_Name").formParam("authPort", "21852").formParam("accountingPort", "21852")
                .formParam("nasMode", "catch-all").formParam("catchAllAddress", "0.0.0.0/0")
                .when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("lowercase letters, digits and -"), page);
        assertTrue(page.contains("the same port as RADIUS authentication (UDP)"));
        assertTrue(page.contains("every address: name the sites"));
        assertTrue(page.contains("value=\"Bad_Name\""), "what was typed stays");
        assertEquals(before, FakeServerApi.WRITES.size(), "nothing sent");
        page = post(ada).formParam("name", "marina").formParam("authPort", "21812").formParam("accountingPort", "21863")
                .formParam("nasMode", "individual").when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("authentication: UDP port 21812 is already used by the virtual server harbour"), page);
        assertTrue(auditOf("marina").isEmpty(), "nothing recorded");
    }

    @Test
    void anEditKeepsTheSettingsTheFormDoesNotOwnAndRefusesAStaleVersion() {
        long version = FakeServerApi.put("garden", Map.of("accounting.port", "21873", "auth.port", "21872",
                "auth.reject.delay", "0s"));
        String ada = session("ada");
        String form = get(ada, "/vservers/garden/edit");
        assertTrue(form.contains("value=\"21872\"") && form.contains("name=\"version\" value=\"" + version + "\""), form);
        post(ada).formParam("version", version).formParam("authPort", "21872").formParam("accountingPort", "21874")
                .formParam("dtls", "on").formParam("dtlsPort", "22084").formParam("nasMode", "individual")
                .when().post("/vservers/garden/edit").then().statusCode(303)
                .header("Location", containsString("/vservers/garden?done=saved"));
        assertEquals("PUT /virtual-servers/garden " + version + " {\"settings\":{\"accounting.port\":\"21874\","
                + "\"auth.port\":\"21872\",\"auth.reject.delay\":\"0s\",\"dtls.port\":\"22084\"}}", lastWrite());
        AuditEntry e = auditOf("garden").getFirst();
        assertEquals("21873 → 21874", e.details().get("accounting port (UDP)"), "in words: " + e.details());
        assertEquals("none → 22084", e.details().get("DTLS port"));
        assertTrue(e.sentence().contains("accounting port (UDP) 21873 → 21874") && e.sentence().contains("DTLS port none → 22084"),
                "the sentence says from what to what: a change and its undo read apart: " + e.sentence());
        assertFalse(e.details().containsKey("auth.reject.delay"), "unchanged");
        assertTrue(get(ada, "/vservers/garden?done=saved").contains("Saved."));
        String stale = post(ada).formParam("version", version).formParam("authPort", "21872").formParam("accountingPort", "21875")
                .formParam("nasMode", "individual").when().post("/vservers/garden/edit").then().statusCode(200)
                .extract().asString();
        assertTrue(stale.contains("Someone changed garden while you were editing it") && stale.contains("value=\"21875\""), stale);
    }

    @Test
    void addingACatchAllAsksForThePasswordAndShowsItsSecretOnce() {
        long version = FakeServerApi.put("pier", Map.of("accounting.port", "21883", "auth.port", "21882"));
        String ada = session("ada");
        int before = FakeServerApi.WRITES.size();
        var fields = Map.of("version", Long.toString(version), "authPort", "21882", "accountingPort", "21883",
                "nasMode", "catch-all", "catchAllAddress", "203.0.113.0/29", "catchAllIdentity", "nas-identifier");
        String ask = post(ada).formParams(fields).when().post("/vservers/pier/edit").then().statusCode(200).extract().asString();
        assertTrue(ask.contains("confirm it's you") && ask.contains("name=\"password\""), ask);
        String wrong = post(ada).formParams(fields).formParam("password", "nope").when().post("/vservers/pier/edit")
                .then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right."));
        assertEquals(before, FakeServerApi.WRITES.size(), "nothing sent before the password");
        post(ada).formParams(fields).formParam("password", "ada").when().post("/vservers/pier/edit").then().statusCode(303)
                .header("Location", containsString("/vservers/pier/created"));
        assertTrue(get(ada, "/vservers/pier/created").contains(FakeServerApi.SECRET));
    }

    @Test
    void theConsoleChangesNeitherTheFilesNorRowsWithHiddenSettings() {
        String ada = session("ada");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/harbour/edit").then().statusCode(404);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/harbour/delete").then().statusCode(404);
        assertFalse(get(ada, "/vservers/harbour").contains("/vservers/harbour/edit"));
        FakeServerApi.put("vault", Map.of("accounting.port", "21893", "auth.store.db.password", "s3cret"));
        String page = get(ada, "/vservers/vault");
        assertFalse(page.contains("/vservers/vault/edit"), "a write would store (hidden)");
        assertTrue(page.contains("change it with the admin tool"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/vault/edit").then().statusCode(404);
        FakeServerApi.put("bay", Map.of("accounting.port", "21903"));
        assertTrue(get(session("otto"), "/vservers/bay").contains("UDP 21903") && !get(session("otto"), "/vservers/bay").contains("Delete…"),
                "operators read only");
    }

    @Test
    void anOldPortIsShownWithItsTrafficAndClosed() {
        FakeServerApi.put("quay", Map.of("accounting.port", "21913"));
        FakeServerApi.DRAINING.put("quay", 21910);
        String ada = session("ada");
        String page = get(ada, "/vservers/quay");
        assertTrue(page.contains("old port, still open") && page.contains("3 requests") && page.contains("Close UDP 21910"), page);
        assertTrue(page.contains("<a class=\"btn small\" href=\"/vservers/quay/ports/21910/close\">Close UDP 21910…</a>")
                && !page.contains("data-confirm=\"Close"), "a confirm page, not a browser dialog");
        String confirm = get(ada, "/vservers/quay/ports/21910/close");
        assertTrue(confirm.contains("<h1>Close UDP 21910?</h1>") && confirm.contains("3 requests reached it since the move:"
                + " a device still sends to it") && confirm.contains("they must use <span class=\"mono\">UDP 21913</span>"),
                "the port, its traffic since the move, and what stops: " + confirm);
        assertTrue(get(ada, "/vservers/quay/delete").contains("21910/udp (old port, still open)"),
                "Delete names the old port too");
        post(ada).when().post("/vservers/quay/ports/21910/close").then().statusCode(303)
                .header("Location", containsString("done=closed"));
        assertTrue(lastWrite().startsWith("POST /virtual-servers/quay/ports/21910/close"));
        assertFalse(get(ada, "/vservers/quay").contains("Close 21910"));
        assertTrue(auditOf("quay").getFirst().sentence().contains("Closed port 21910"));
        String again = post(ada).when().post("/vservers/quay/ports/21910/close").then().statusCode(200).extract().asString();
        assertTrue(again.contains("No such port to close."), again);
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when().get("/vservers/quay/ports/21910/close")
                .then().statusCode(303); // closed meanwhile: back to General
    }

    @Test
    void deleteNeedsTheTypedNameAndThePasswordAndSaysWhatStops() {
        long version = FakeServerApi.put("dock", Map.of("accounting.port", "21923", "catch-all.address", "192.0.2.0/28"));
        String ada = session("ada");
        String page = get(ada, "/vservers/dock/delete");
        assertTrue(page.contains("21923/udp") && page.contains("dock-catch-all") && page.contains("12 requests")
                && page.contains("shared secret is gone"), page);
        assertTrue(page.contains("<label><span>Type <span class=\"mono\">dock</span> to confirm</span><input")
                && page.contains("class=\"card vs-danger narrow-card\""), "the label on one line, a narrow card");
        String wrongName = post(ada).formParam("version", version).formParam("typed", "dok").formParam("password", "ada")
                .when().post("/vservers/dock/delete").then().statusCode(200).extract().asString();
        assertTrue(wrongName.contains("Type dock to confirm."));
        assertTrue(auditOf("dock").stream().anyMatch(x -> x.sentence().equals("Refused to delete virtual server dock:"
                + " the name typed to confirm it did not match")), "a wrong name leaves a trace");
        String wrongPassword = post(ada).formParam("version", version).formParam("typed", "dock").formParam("password", "x")
                .when().post("/vservers/dock/delete").then().statusCode(200).extract().asString();
        assertTrue(wrongPassword.contains("That password or code is not right."));
        assertTrue(FakeServerApi.ROWS.containsKey("dock"));
        post(ada).formParam("version", version).formParam("typed", "dock").formParam("password", "ada")
                .when().post("/vservers/dock/delete").then().statusCode(303)
                .header("Location", containsString("/vservers?deleted=dock"));
        assertEquals("DELETE /virtual-servers/dock " + version + " ", lastWrite());
        assertFalse(FakeServerApi.ROWS.containsKey("dock"));
        assertTrue(get(ada, "/vservers?deleted=dock").contains("dock is deleted"));
        AuditEntry e = auditOf("dock").getFirst();
        assertEquals(AuditEntry.Kind.DELETE, e.kind());
        assertEquals("Deleted virtual server dock", e.sentence());
        String log = get(ada, "/audit?object=dock");
        assertTrue(log.contains("<a class=\"mono muted\" href=\"/audit?object=dock\" title=\"Deleted since: its history\">dock</a>"
                + " <span class=\"muted\">deleted</span>") && !log.contains("href=\"/vservers/dock\""),
                "a deleted server is not linked as if it were there: " + log);
        assertTrue(audit.recent(50).stream().anyMatch(x -> x.sentence().equals("Confirmed the password to delete virtual"
                + " server dock")), "the password line says which action it confirmed");
        assertTrue(audit.recent(50).stream().anyMatch(x -> x.sentence().startsWith("Wrong password when confirming to"
                + " delete virtual server dock")), "and so does a wrong one");
    }

    @Test
    void theFirewallRuleNamesItsNasClientsAndALoopbackAddressIsFlagged() {
        FakeServerApi.put("cove", Map.of("accounting.port", "21943", "auth.port", "21942"));
        FakeServerApi.NAS.put("cove-sw", new FakeServerApi.NasRow(Map.of("address", "10.44.0.0/24", "virtual-server", "cove"),
                java.util.Set.of("secret"), 900));
        String ada = session("ada");
        assertTrue(get(ada, "/vservers/cove").contains("allow udp 10.44.0.0/24 → every RADIUS server : 21942,21943"));
        String loop = post(ada).formParam("name", "Bad_Name").formParam("host", "127.0.0.1").formParam("authPort", "21952")
                .formParam("accountingPort", "21953").formParam("nasMode", "individual").when().post("/vservers/new")
                .then().statusCode(200).extract().asString();
        assertTrue(loop.contains("127.0.0.1 is a loopback address"), loop);
        assertFalse(get(ada, "/vservers/new").contains("is a loopback address"), "10.8.0.10 is default's: no warning");
    }

    @Test
    void aRefusedFormSaysWhatToFixAtTheTopInPlainWordsAndOffersOnlyTheServersTransports() {
        String ada = session("ada");
        String form = get(ada, "/vservers/new");
        assertTrue(form.contains("name=\"radsec\" value=\"on\" data-enables=\"radsecPort\" disabled>")
                && form.contains("RadSec <span class=\"muted\">RADIUS over TLS</span><span class=\"vs-off\">not enabled on the RADIUS"
                        + " servers"), form);
        assertTrue(form.contains("name=\"dtls\" value=\"on\" data-enables=\"dtlsPort\">"), "DTLS is on");
        String page = post(ada).formParam("name", "lagoon").formParam("authPort", "1812").formParam("accountingPort", "21963")
                .formParam("nasMode", "individual").when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("Not created: 1 thing to fix below."), page);
        assertTrue(page.contains("RADIUS authentication (UDP): UDP port 1812 is already used by the virtual server default"),
                "found by the console, before asking the servers: " + page);
        assertFalse(page.contains("server.auth.port"), "the key stays out of the words");
        assertEquals("TACACS+ is not enabled on the RADIUS servers (tacacs.enabled): leave it off here, or have it enabled"
                + " there first", ServerWords.plain("virtual-server.x.tacacs.plain.port: needs tacacs.enabled"));
        assertEquals("RadSec is not enabled on the RADIUS servers (radsec.enabled): leave it off here, or have it enabled"
                + " there first", ServerWords.plain("virtual-server.x.radsec.port: needs radsec.enabled (its certificates are radsec.*)"));
        assertEquals("something else", ServerWords.plain("something else"));
    }

    @Test
    void aStoredVirtualServersApiTokenIsMadeRotatedAndItsOverlapEnded() {
        FakeServerApi.put("lagoon", Map.of("accounting.port", "21975"));
        String ada = session("ada");
        String acct = get(ada, "/vservers/lagoon"); // on General, under Access
        assertTrue(acct.contains("none: only the cluster&#39;s token reaches it") || acct.contains("none: only the cluster's"
                + " token reaches it"), acct);
        assertTrue(acct.contains("href=\"/vservers/lagoon/api-token\">Make one…</a>"), "its first, from the tab");
        String form = get(ada, "/vservers/lagoon/api-token");
        assertTrue(form.contains("lagoon has none yet: this makes its first.") && form.contains("It is <b>not</b> the NAS"
                + " clients&#39; shared secret") || form.contains("It is <b>not</b> the NAS clients' shared secret"), form);
        String wrong = post(ada).formParam("overlap", "24h").formParam("password", "x").when()
                .post("/vservers/lagoon/api-token").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right."));
        post(ada).formParam("overlap", "0s").formParam("password", "ada").when().post("/vservers/lagoon/api-token").then()
                .statusCode(303).header("Location", containsString("/vservers/lagoon/api-token/rotated"));
        String made = given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/lagoon/api-token/rotated").then()
                .statusCode(200).header("Cache-Control", "no-store").extract().asString();
        assertTrue(made.contains("value=\"" + FakeServerApi.ROTATED_TOKEN + "\"") && made.contains("no: only the new one"),
                made);
        assertFalse(get(ada, "/vservers/lagoon/api-token/rotated").contains(FakeServerApi.ROTATED_TOKEN), "shown once");

        acct = get(ada, "/vservers/lagoon");
        assertTrue(acct.contains("set: CoA, Disconnect and traces of lagoon only") && acct.contains(">Rotate…</a>"), acct);
        assertTrue(get(ada, "/vservers/lagoon/api-token").contains("The old token keeps working for"), "now a rotation");
        post(ada).formParam("overlap", "24h").formParam("password", "ada").when().post("/vservers/lagoon/api-token").then()
                .statusCode(303);
        String rotated = get(ada, "/vservers/lagoon/api-token/rotated");
        assertTrue(rotated.contains("until 2 Jan, 03:04 UTC") && rotated.contains("/vservers/lagoon/api-token/end-overlap"),
                rotated);
        acct = get(ada, "/vservers/lagoon");
        assertTrue(acct.contains("the previous one accepted until 2 Jan, 03:04 UTC")
                && acct.contains("href=\"/vservers/lagoon/api-token/end-overlap\">End the overlap…</a>"), acct);
        String again = post(ada).formParam("overlap", "24h").formParam("password", "ada").when()
                .post("/vservers/lagoon/api-token").then().statusCode(200).extract().asString();
        assertTrue(again.contains("end that overlap first"), "the servers' refusal said: " + again);
        post(ada).formParam("password", "ada").when().post("/vservers/lagoon/api-token/end-overlap").then().statusCode(303)
                .header("Location", containsString("/vservers/lagoon/acct?done=token-overlap"));
        assertFalse(get(ada, "/vservers/lagoon/acct").contains("the previous one accepted until"));
        assertTrue(audit.recent(30).stream().anyMatch(e -> e.sentence().startsWith("Rotated the API token of virtual"
                + " server lagoon, the previous one accepted for 24h")), "in the audit log");
        assertTrue(given().cookie(SessionTokens.COOKIE, session("otto")).redirects().follow(false).when()
                .get("/vservers/lagoon/api-token").then().extract().statusCode() == 403, "admins only");
    }

    @Test
    void theCatchAllsSecretIsRotatedWithAnOverlapAndTheOverlapEnded() {
        FakeServerApi.put("reef", Map.of("accounting.port", "21973", "catch-all.address", "192.0.2.64/28",
                "catch-all.identity", "called-station-id"));
        FakeServerApi.put("shoal", Map.of("accounting.port", "21974", "catch-all.address", "192.0.2.80/28"));
        String byAddress = get(session("ada"), "/vservers/shoal/nas");
        assertTrue(byAddress.contains("its address: devices behind one NAT address are one device")
                && !byAddress.contains(":SSID</span> after it dropped"), "no identity: by address, not MAC: " + byAddress);
        String ada = session("ada");
        String general = get(ada, "/vservers/reef");
        assertTrue(general.contains("the catch-all&#39;s own") || general.contains("the catch-all's own"), general);
        assertTrue(general.contains("href=\"/vservers/reef/rotate\""));
        assertTrue(get(ada, "/vservers/reef/rotate").contains("The old secret keeps working for"));
        String wrong = post(ada).formParam("overlap", "24h").formParam("password", "x").when().post("/vservers/reef/rotate")
                .then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right."));
        assertFalse(FakeServerApi.PREVIOUS_UNTIL.containsKey("reef"), "nothing rotated");
        post(ada).formParam("overlap", "24h").formParam("password", "ada").when().post("/vservers/reef/rotate").then()
                .statusCode(303).header("Location", containsString("/vservers/reef/rotated"));
        String rotated = given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/reef/rotated").then().statusCode(200)
                .header("Cache-Control", "no-store").extract().asString();
        assertTrue(rotated.contains("value=\"" + FakeServerApi.ROTATED + "\"") && rotated.contains("until 2 Jan, 03:04 UTC"), rotated);
        assertFalse(get(ada, "/vservers/reef/rotated").contains(FakeServerApi.ROTATED), "shown once");
        general = get(ada, "/vservers/reef");
        assertTrue(general.contains("the previous one is accepted until 2 Jan, 03:04 UTC") && general.contains("/vservers/reef/end-overlap"));
        assertFalse(general.contains("href=\"/vservers/reef/rotate\""), "no second rotation during an overlap");
        assertTrue(general.contains("requests since the rotation: <b>1240</b> with the new secret, <b>8310</b> with the previous")
                && general.contains("counted per secret, not per device") && !general.contains("devices already on the new one"),
                "the servers count requests per secret, not devices: " + general);
        String nas = get(ada, "/vservers/reef/nas");
        assertTrue(nas.contains("<h2>Catch-all</h2>") && nas.contains("<span class=\"mono\">192.0.2.64/28</span>")
                && nas.contains("Called-Station-Id") && nas.contains(":SSID</span> after it dropped")
                && nas.contains("required on logins") && nas.contains("<b>8310</b> with the previous")
                && nas.contains("/vservers/reef/end-overlap"), "the catch-all on its NAS tab, with its rotation: " + nas);
        assertTrue(nas.contains("matched before the catch-all&#39;s range") || nas.contains("matched before the catch-all's range"),
                "the precedence of an address of its own");
        assertTrue(get(ada, "/vservers/reef/end-overlap").contains("<b>8310</b> with the previous. Is the previous one"),
                "the counts where the overlap is ended");
        String form = get(ada, "/vservers/reef/nas/new");
        assertTrue(form.contains("range (<span class=\"mono\">192.0.2.64/28</span>) is matched first"), form);
        post(ada).formParam("password", "ada").when().post("/vservers/reef/end-overlap").then().statusCode(303)
                .header("Location", containsString("done=overlap"));
        assertTrue(get(ada, "/vservers/reef?done=overlap").contains("only the new secret is accepted"));
        List<AuditEntry> entries = auditOf("reef");
        assertTrue(entries.stream().allMatch(x -> x.kind() == AuditEntry.Kind.SECURITY) && entries.size() == 2, entries.toString());
        assertTrue(entries.stream().noneMatch(x -> x.details().toString().contains(FakeServerApi.ROTATED)));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/harbour/rotate").then().statusCode(404);
    }

    @Test
    void portsAreNamedByTheirPurposeAndTransportTogether() {
        FakeServerApi.put("tide", Map.of("accounting.port", "21983", "auth.port", "21982", "tcp.auth.port", "21986",
                "tcp.accounting.port", "21987", "tacacs.tls.port", "21989", "tacacs.plain.port", "21988"));
        String general = get(session("ada"), "/vservers/tide");
        assertTrue(general.contains("TCP 21986</span> authentication over TCP")
                && general.contains("TCP 21987</span> accounting over TCP")
                && general.contains("TCP 21989</span> TACACS+ over TLS")
                && general.contains("TCP 21988</span> TACACS+ <"), general);
        assertTrue(general.contains("UDP 21982</span> authentication <"), "the UDP one is the authentication port");
        assertTrue(general.contains("radclient auth --server &lt;radius server&gt;:21982")
                || general.contains("radclient auth --server <radius server>:21982"), "not the TCP one");
    }

    @Test
    void eachTransportHasItsOwnSourcesTestsAndANoticeWhileNoDeviceUsesIt() {
        FakeServerApi.put("quartz", Map.of("accounting.port", "22003", "auth.port", "22002", "radsec.port", "22004",
                "tacacs.plain.port", "22008", "catch-all.address", "198.51.100.0/28"));
        String ada = session("ada");
        String general = get(ada, "/vservers/quartz");
        assertTrue(general.contains("allow udp 198.51.100.0/28 → every RADIUS server : 22002,22003")
                && general.contains("allow tcp &lt;its RadSec devices&#39; addresses&gt; → every RADIUS server : 22004")
                        | general.contains("allow tcp <its RadSec devices' addresses> → every RADIUS server : 22004"),
                "the catch-all's range is UDP's only: " + general);
        assertTrue(general.contains("Listening, but no device can use it yet") && general.contains("<b>RadSec</b>")
                && general.contains("<b>TACACS+</b>") && !general.contains("<b>RADIUS over UDP</b> <span"),
                "UDP has its catch-all; RadSec and TACACS+ have no device: " + general);
        assertTrue(general.contains("Harbour Devices CA") && general.contains(">radsec</span> unless its entry sets one"),
                "the CA to sign a device's certificate and RadSec's own secret");
        assertTrue(general.contains("radclient auth --transport radsec") && general.contains("radclient tacacs login"),
                "a test for each transport");
        assertTrue(get(ada, "/vservers/quartz/nas").contains("Listening, but no device can use it yet"));
        FakeServerApi.NAS.put("quartz-ap", new FakeServerApi.NasRow(Map.of("radsec", "true", "radsec.identity",
                "ap.quartz.example", "virtual-server", "quartz"), java.util.Set.of(), 990));
        general = get(ada, "/vservers/quartz");
        assertTrue(general.contains("allow tcp any address → every RADIUS server : 22004   # quartz-ap: known by certificate"),
                "by certificate, and why: " + general);
        assertFalse(general.contains("<b>RadSec</b> <span"), "RadSec has a device now");
        String nasForm = get(ada, "/vservers/quartz/nas/new");
        assertTrue(nasForm.contains("Harbour Devices CA") && nasForm.contains("not the UDP one"), nasForm);
    }

    @Test
    void theUsualMistakesComeBackTogether() {
        String page = post(session("ada")).formParam("name", "Bad_Name").formParam("authPort", "21812")
                .formParam("accountingPort", "22013").formParam("radsec", "on").formParam("radsecPort", "22014")
                .formParam("nasMode", "individual").when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("Not created: 3 things to fix below."), page);
        assertTrue(page.contains("UDP port 21812 is already used by the virtual server harbour")
                && page.contains("RadSec is not enabled on the RADIUS servers (radsec.enabled)")
                && page.contains("lowercase letters, digits and -"), page);
    }

    @Test
    void radiusOverUdpCanBeUntickedWhenAnotherTransportIsTicked() {
        String ada = session("ada");
        String form = get(ada, "/vservers/new");
        assertTrue(form.contains("name=\"udp\" value=\"on\" data-enables=\"authPort accountingPort\" checked"), form);
        postWithoutUdp(ada).formParam("name", "dtls-only").formParam("authPort", "22022").formParam("accountingPort", "22023")
                .formParam("dtls", "on").formParam("dtlsPort", "22025").formParam("nasMode", "individual")
                .when().post("/vservers/new").then().statusCode(303);
        assertEquals("POST /virtual-servers null {\"name\":\"dtls-only\",\"settings\":{\"dtls.port\":\"22025\"}}",
                lastWrite(), "unticked: its UDP ports are not sent, even if the browser sent their numbers");
        assertEquals("Created virtual server dtls-only (DTLS 22025)", auditOf("dtls-only").getFirst().sentence());
        String none = postWithoutUdp(ada).formParam("name", "nothing").formParam("nasMode", "individual")
                .when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(none.contains("Transports: tick at least one"), none);
        String catchAll = postWithoutUdp(ada).formParam("name", "nat-aps").formParam("dtls", "on")
                .formParam("dtlsPort", "22035").formParam("nasMode", "catch-all").formParam("catchAllAddress", "192.0.2.0/28")
                .when().post("/vservers/new").then().statusCode(200).extract().asString();
        assertTrue(catchAll.contains("a catch-all is RADIUS over UDP"), catchAll);
    }

    @Test
    void theListNamesACatchAllAndMarksTransportsNoDeviceUses() {
        FakeServerApi.put("cove-ca", Map.of("accounting.port", "22113", "catch-all.address", "192.0.2.128/28",
                "radsec.port", "22114"));
        String list = get(session("vera"), "/vservers");
        assertTrue(list.contains("<th>Ports</th>"), "not only UDP any more");
        String row = list.substring(list.indexOf(">cove-ca</a>"));
        row = row.substring(0, row.indexOf("</tr>"));
        assertTrue(row.contains("<td>catch-all</td>") && row.contains(">1 unused</a>"), "the catch-all, and RadSec"
                + " with no device: " + row);
    }

    @Test
    void tacacsPlainAndTlsAreTickedApart() {
        FakeServerApi.TACACS.set(true);
        try {
            tacacsApart();
        } finally {
            FakeServerApi.TACACS.set(false);
        }
    }

    private void tacacsApart() {
        String ada = session("ada");
        post(ada).formParam("name", "kelp").formParam("host", "").formParam("authPort", "22101")
                .formParam("accountingPort", "22102").formParam("tacacsPlain", "on").formParam("tacacsPlainPort", "22103")
                .formParam("tacacsTlsPort", "22104") // pre-filled, its box not ticked: not opened
                .formParam("nasMode", "individual")
                .when().post("/vservers/new").then().statusCode(303);
        String sent = FakeServerApi.WRITES.getLast();
        assertTrue(sent.contains("\"tacacs.plain.port\":\"22103\"") && !sent.contains("tacacs.tls.port"), sent);
        String form = get(ada, "/vservers/new");
        assertTrue(form.contains("name=\"tacacsTls\"") && form.contains("name=\"tacacsPlain\"")
                && form.contains("RadSec <span class=\"muted\">RADIUS over TLS") && form.contains("1812/1813 are default's"),
                form);
    }

    @Test
    void anEditOffersAnOffTransportAPortNextToItsOwn() {
        FakeServerApi.put("cove2", Map.of("accounting.port", "22263", "auth.port", "22262"));
        String edit = get(session("ada"), "/vservers/cove2/edit");
        assertTrue(edit.contains("name=\"radsecPort\" type=\"number\" min=\"1\" max=\"65535\" value=\"22264\"")
                && edit.contains("name=\"dtlsPort\" type=\"number\" min=\"1\" max=\"65535\" value=\"22265\""),
                "its own block, 22262 on: " + edit);
        assertTrue(edit.contains("Changing a catch-all&#39;s addresses asks for your password")
                || edit.contains("Changing a catch-all's addresses asks for your password"), "what asks, said");
    }

    @Test
    void itsCertificatesArePickedFromTheStoredOnesAndAFilesKeyGoesWithItsFile() {
        FakeServerApi.certificatesFixture();
        long version = FakeServerApi.put("quay", Map.of("accounting.port", "22093", "tacacs.tls.port", "22094",
                "tacacs.tls.certificate", "/etc/radiusward/tls/quay.pem", "tacacs.tls.key", "/etc/radiusward/tls/quay.key",
                "tacacs.tls.ca", "/etc/radiusward/tls/quay-ca.pem"));
        FakeServerApi.TACACS.set(true);
        try {
            picked(version);
        } finally {
            FakeServerApi.TACACS.set(false);
        }
    }

    private void picked(long version) {
        String ada = session("ada");
        String form = get(ada, "/vservers/quay/edit");
        assertTrue(form.contains("<select name=\"tacacsCertificate\">")
                && form.contains(">default&#39;s — radius.example.org (file)</option>"), "default's, named: " + form);
        assertTrue(form.contains("<option value=\"db:guest.harbour\">guest.harbour.example — guest.harbour, until ")
                && form.contains(" · also harbour</option>"), "a stored one, marked when another uses it");
        assertTrue(form.contains("<option value=\"db:harbour-devices\">Harbour Devices CA — harbour-devices · harbour&#39;s"
                + " too</option>") || form.contains("<option value=\"db:harbour-devices\">Harbour Devices CA — harbour-devices"
                + " · harbour's too</option>"), "a CA another tenant uses, said");
        assertTrue(form.contains("<option value=\"/etc/radiusward/tls/quay.pem\" selected>file /etc/radiusward/tls/quay.pem"
                + " (as set now)</option>"), "the file it names now, kept");

        String alone = post(ada).formParam("version", version).formParam("accountingPort", "22093")
                .formParam("udp", "on").formParam("tacacsTls", "on").formParam("tacacsTlsPort", "22094")
                .formParam("tacacsCertificate", "db:guest.harbour").formParam("tacacsCa", "")
                .formParam("nasMode", "individual").when().post("/vservers/quay/edit").then().statusCode(200)
                .extract().asString();
        assertTrue(alone.contains("a certificate of its own needs a trusted CA of its own"), alone);

        var saved = post(ada).formParam("version", version).formParam("accountingPort", "22093").formParam("udp", "on")
                .formParam("tacacsTls", "on").formParam("tacacsTlsPort", "22094")
                .formParam("tacacsCertificate", "db:guest.harbour").formParam("tacacsCa", "db:harbour-devices")
                .formParam("nasMode", "individual").when().post("/vservers/quay/edit");
        assertEquals(303, saved.statusCode(), saved.asString());
        String written = lastWrite();
        assertTrue(written.contains("\"tacacs.tls.certificate\":\"db:guest.harbour\"")
                && written.contains("\"tacacs.tls.ca\":\"db:harbour-devices\"") && !written.contains("tacacs.tls.key"),
                "the stored ones, and the file's key gone with its file: " + written);
        String noCa = post(ada).formParam("version", version).formParam("accountingPort", "22093")
                .formParam("udp", "on").formParam("tacacsTls", "on").formParam("tacacsTlsPort", "22094")
                .formParam("tacacsRevocation", "ocsp").formParam("nasMode", "individual")
                .when().post("/vservers/quay/edit").then().statusCode(200).extract().asString();
        assertTrue(noCa.contains("checking revocation needs a trusted CA of its own"), "revocation goes with its own CA");
        AuditEntry e = auditOf("quay").getFirst();
        assertEquals("/etc/radiusward/tls/quay.pem → guest.harbour", e.details().get("TACACS+ over TLS certificate"),
                e.details().toString());
        assertEquals("/etc/radiusward/tls/quay.key → none", e.details().get("TACACS+ over TLS key file"));

        long now = FakeServerApi.ROWS.get("quay").version();
        var revoked = post(ada).formParam("version", now).formParam("accountingPort", "22093").formParam("udp", "on")
                .formParam("tacacsTls", "on").formParam("tacacsTlsPort", "22094")
                .formParam("tacacsCertificate", "db:guest.harbour").formParam("tacacsCa", "db:harbour-devices")
                .formParam("tacacsRevocation", "crl").formParam("tacacsCrl", "/etc/radiusward/tls/devices.crl")
                .formParam("tacacsSoftFail", "true").formParam("tacacsOcspUrl", "http://not-sent")
                .formParam("nasMode", "individual").when().post("/vservers/quay/edit");
        assertEquals(303, revoked.statusCode(), revoked.asString());
        String withCrl = lastWrite();
        assertTrue(withCrl.contains("\"tacacs.tls.revocation\":\"crl\"")
                && withCrl.contains("\"tacacs.tls.crl\":\"/etc/radiusward/tls/devices.crl\"")
                && withCrl.contains("\"tacacs.tls.revocation.soft.fail\":\"true\"") && !withCrl.contains("not-sent"),
                "revocation by CRL, soft-fail; the OCSP URL of the other choice not sent: " + withCrl);
    }

    /** Delete names everything that goes: its own authentication settings and IP pools too, ports in order. */
    @Test
    void deleteListsItsAuthenticationAndPoolsAndPortsInOrder() {
        FakeServerApi.put("berth", Map.of("accounting.port", "22513", "auth.port", "22512", "radsec.port", "22510",
                "auth.stores", "staff", "auth.store.staff.type", "file", "auth.store.staff.path", "/etc/staff",
                "auth.pools", "berth-pool", "auth.pool.berth-pool.range", "10.77.0.10-10.77.0.20",
                "auth.counters", "daily"));
        String page = get(session("ada"), "/vservers/berth/delete");
        assertTrue(page.contains("its own authentication settings go: identity store <span class=\"mono\">staff</span>;"
                + " usage counter <span class=\"mono\">daily</span>"), "its own settings named: " + page);
        assertTrue(page.contains("its IP pool goes: <a class=\"mono\" href=\"/realms?selected=pool:berth-pool\">berth-pool</a>"),
                "its pool named, a link");
        assertTrue(page.indexOf("22510/udp") < page.indexOf("22512/udp") && page.indexOf("22512/udp") < page.indexOf("22513/udp"),
                "the ports in order");
        assertEquals(List.of("UDP 1812", "UDP 1813", "TCP 2083"), VirtualServersResource.inPortOrder(
                List.of("TCP 2083", "UDP 1813", "UDP 1812")));
    }

    /** New and Edit: a section list whose every link has its target, and the save bar that stays in view. */
    @Test
    void theFormHasItsSectionsAndASaveBar() {
        String page = get(session("ada"), "/vservers/new");
        for (String id : List.of("vs-name", "transports", "certificates", "nas-clients")) {
            assertTrue(page.contains("<a href=\"#" + id + "\">") && page.contains("id=\"" + id + "\""),
                    "the section " + id + " and its link");
        }
        assertTrue(page.matches("(?s).*<div class=\"save-bar\">.*<div class=\"vs-buttons\"><button type=\"submit\""
                + " class=\"btn primary\">Create.*"), "Create in the bar that stays in view");
        assertTrue(page.contains("<details class=\"vs-preview-strip\"><summary><b>You will get</b> <span data-preview-strip>")
                && page.contains("data-strip=\""), "the one line a narrow screen shows, from the panel's own words");
    }

    @jakarta.inject.Inject
    VirtualServers previewServers;

    @jakarta.inject.Inject
    NasClients previewNas;

    /** New and Edit: "what you will get" beside the form, filled in as it opens and as it changes. */
    @Test
    void thePanelShowsWhatSavingGives() {
        String ada = session("ada");
        String page = get(ada, "/vservers/new");
        assertTrue(page.contains("<h2>What you will get</h2>") && page.contains("<div id=\"vs-preview\"")
                && page.contains("hx-post=\"/vservers/new/preview\""), "the panel, and what refreshes it: " + page);
        assertTrue(page.contains("Not ready to save:") && !page.contains("Ready to save.")
                && page.matches("(?s).*<ul class=\"vs-preview-notes bad\"><li>Name: [^<]+</li>.*"),
                "an empty form is not ready from the start, the name first: " + page);
        assertFalse(page.contains("Not saved") || page.contains("aria-invalid=\"true\""),
                "its fields are not marked before anyone typed");
        String preview = post(ada).formParam("name", "pier").formParam("udp", "on").formParam("authPort", "22700")
                .formParam("accountingPort", "22701").formParam("radsec", "on").formParam("radsecPort", "22702")
                .formParam("nasMode", "entries").when().post("/vservers/new/preview").then().statusCode(200).extract()
                .asString();
        assertTrue(preview.contains("<b>RADIUS over UDP</b> <span class=\"mono\">22700/22701</span>")
                && preview.contains("<b>RadSec</b> <span class=\"mono\">22702</span>"), "its ports: " + preview);
        assertTrue(preview.contains("allow udp &lt;NAS clients&#39;") || preview.contains("allow udp &lt;NAS clients'"),
                "the firewall rule as General words it: " + preview);
        assertTrue(preview.contains("RadSec and DTLS: no certificate of its own"), "what it lacks");
        assertTrue(preview.contains("Not ready to save:") && preview.contains("RadSec is not enabled on the RADIUS servers")
                && !preview.contains("<html"), "the panel alone, with what the servers would refuse: " + preview);
        String ready = post(ada).formParam("name", "pier3").formParam("udp", "on").formParam("authPort", "22730")
                .formParam("accountingPort", "22731").formParam("nasMode", "entries").when().post("/vservers/new/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(ready.contains("Ready to save.") && !ready.contains("no certificate of its own"), "UDP only: " + ready);
        FakeServerApi.put("taken", Map.of("accounting.port", "22711"));
        String clash = post(ada).formParam("name", "pier2").formParam("udp", "on").formParam("authPort", "22710")
                .formParam("accountingPort", "22711").formParam("nasMode", "entries").when().post("/vservers/new/preview")
                .then().statusCode(200).extract().asString();
        assertTrue(clash.contains("Not ready to save:") && clash.contains("22711"), "a port in use, before saving: " + clash);
        int writes = FakeServerApi.WRITES.size();
        assertEquals(writes, FakeServerApi.WRITES.size(), "a preview writes nothing");
        given().cookie(SessionTokens.COOKIE, session("vera")).redirects().follow(false).when().get("/vservers/new").then()
                .statusCode(403);
    }

    /** The panel's firewall rule is General's for the same settings: the same code, not a copy of it. */
    @Test
    void thePanelAgreesWithTheGeneralTab() {
        FakeServerApi.put("quay2", Map.of("accounting.port", "22721", "auth.port", "22720", "radsec.port", "22722",
                "tcp.auth.port", "22723", "tcp.accounting.port", "22724", "catch-all.address", "192.0.2.0/28"));
        VirtualServers.VirtualServer v = previewServers.one("quay2").servers().getFirst();
        NasClients.Listing nas = previewNas.of("quay2");
        VirtualServers.VirtualServer previewed = VirtualServerEditResource.previewed(VirtualServerForm.of("quay2",
                v.settings()), v.settings());
        assertEquals(Reach.firewall(v, nas), Reach.firewall(previewed, nas));
        assertEquals(Reach.transports(v, nas).stream().map(Reach.Transport::portsText).toList(),
                Reach.transports(previewed, nas).stream().map(Reach.Transport::portsText).toList());
    }

    /** Edit with nothing changed: nothing sent, nothing recorded, "Nothing to save". */
    @Test
    void anEditWithNothingChangedSavesNothing() {
        long version = FakeServerApi.put("still", Map.of("accounting.port", "22951", "auth.port", "22950"));
        int writes = FakeServerApi.WRITES.size();
        post(session("ada")).formParam("version", version).formParam("udp", "on").formParam("authPort", "22950")
                .formParam("accountingPort", "22951").formParam("nasMode", "individual")
                .when().post("/vservers/still/edit").then().statusCode(303)
                .header("Location", containsString("/vservers/still?done=unchanged"));
        assertEquals(writes, FakeServerApi.WRITES.size(), "nothing sent");
        assertTrue(auditOf("still").isEmpty(), "nothing recorded");
        assertTrue(get(session("ada"), "/vservers/still?done=unchanged").contains("Nothing to save: it is as it was."));
    }
}
