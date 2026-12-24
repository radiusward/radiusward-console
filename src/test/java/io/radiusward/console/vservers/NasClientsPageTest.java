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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * A virtual server's NAS clients (VS3) against a stand-in for the RADIUS servers' {@code /nas-clients}: the list with
 * the file's entries, Add with the secrets made by the servers and shown once, Edit keeping what the form does not show,
 * a new secret, TACACS+ plain and back, Delete with the password, and the audit log without a secret.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class NasClientsPageTest {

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
    /** As the form posts it by default: RADIUS over UDP ticked. */
    private static RequestSpecification post(String session) {
        return postWithoutUdp(session).formParam("udp", "on");
    }

    private static RequestSpecification postWithoutUdp(String session) {
        return TestForms.form().cookie(SessionTokens.COOKIE, session).redirects().follow(false)
                .header("X-Forwarded-For", "203.0.113." + (NEXT.incrementAndGet() % 250 + 1));
    }

    private List<AuditEntry> auditOf(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).toList();
    }

    @Test
    void theTabListsTheFilesAndTheDatabasesEntriesOfItsVirtualServerOnly() {
        FakeServerApi.NAS.put("harbour-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.9.0.5", "virtual-server", "harbour"), Set.of("secret", "tacacs.key"), 77));
        String vera = get(session("vera"), "/vservers/harbour/nas");
        assertTrue(vera.contains(">hotel</a><div class=\"muted cert-sub nas-under\">") && vera.contains("81.2.69.160/29")
                && vera.contains("MAC (Called-Station-Id)") && vera.contains("<th class=\"col-fold\">Recognised by</th>")
                && vera.contains("<th class=\"col-fold\">Kept in</th>"), "folded under the name when narrow: " + vera);
        assertTrue(vera.contains("href=\"/nas?selected=harbour-sw&amp;vs=harbour\">harbour-sw</a>")
                && vera.contains("UDP · TACACS+ (plain)") && vera.contains("<span class=\"badge\">database</span>")
                && vera.contains("default vendor"), "the same words as the NAS clients page, names linked: " + vera);
        assertFalse(vera.contains(">core</td>"), "default's entry is not harbour's");
        assertTrue(vera.contains("<th>Last request</th>") && vera.contains("Dropped: from no NAS client of harbour")
                && vera.contains("<td class=\"mono\">10.0.6.33</td>") && !vera.contains("198.51.100.77"),
                "its own dropped senders only, default's not: " + vera);
        assertFalse(vera.contains("Add NAS client") || vera.contains("/nas/harbour-sw/edit"), "viewers read only");
        String ada = get(session("ada"), "/vservers/harbour/nas");
        assertTrue(ada.contains("+ Add NAS client") && ada.contains("/vservers/harbour/nas/harbour-sw/edit"));
        assertTrue(ada.contains("href=\"/vservers/harbour/nas/new?address=10.0.6.33&amp;entry=access-sw-15\""),
                "a dropped sender added from here stays on harbour's tab");
        String found = get(session("vera"), "/vservers/harbour/nas?q=sw");
        assertTrue(found.contains(">harbour-sw</a>") && !found.contains(">hotel</a><div")
                && found.contains("value=\"sw\""), "searched by name: " + found);
        assertTrue(get(session("vera"), "/vservers/harbour/nas?q=81.2.69").contains(">hotel</a><div"), "and by address");
        String none = get(session("vera"), "/vservers/harbour/nas?q=nothing-like-it");
        assertTrue(none.contains("None of harbour") && none.contains("NAS clients matches"), none);
        assertFalse(ada.contains("/vservers/harbour/nas/hotel/edit"), "the file's entry is changed in the file");
        given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/vservers/harbour/nas/hotel/edit").then().statusCode(404);
        given().cookie(SessionTokens.COOKIE, session("otto")).when().get("/vservers/harbour/nas/new").then().statusCode(403);
    }

    @Test
    void addingSendsItsSettingsAndShowsTheSecretsOnce() {
        String ada = session("ada");
        String form = get(ada, "/vservers/harbour/nas/new");
        assertTrue(form.contains("Add NAS client") && form.contains("UDP 21812") && !form.contains("style="), form);
        post(ada).formParam("entry", "access-sw-14").formParam("address", "10.0.1.40").formParam("vendor", "cisco")
                .formParam("tacacs", "plain").formParam("accessMessageAuthenticator", "required")
                .formParam("identity", "").formParam("idleTimeout", "15m")
                .when().post("/vservers/harbour/nas/new").then().statusCode(303)
                .header("Location", containsString("/vservers/harbour/nas/access-sw-14/added"));
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.startsWith("POST /nas-clients null "), sent);
        assertTrue(sent.contains("\"address\":\"10.0.1.40\"") && sent.contains("\"vendor\":\"cisco\"")
                && !sent.contains("\"tacacs\":") && sent.contains("\"virtual-server\":\"harbour\"")
                && sent.contains("\"idle.timeout\":\"15m\"") && sent.contains("\"generate\":\"secret,tacacs.key\""), sent);
        String added = given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/harbour/nas/access-sw-14/added")
                .then().statusCode(200).header("Cache-Control", "no-store").extract().asString();
        assertTrue(added.contains("value=\"" + FakeServerApi.made("secret") + "\"")
                && added.contains("value=\"" + FakeServerApi.made("tacacs.key") + "\""), added);
        String again = get(ada, "/vservers/harbour/nas/access-sw-14/added");
        assertFalse(again.contains(FakeServerApi.made("secret")), "shown once");
        assertTrue(again.contains("not again"));
        AuditEntry e = auditOf("access-sw-14").getFirst();
        assertEquals("Added NAS client access-sw-14 (10.0.1.40; UDP, TACACS+ plain) to harbour", e.sentence());
        assertEquals("made", e.details().get("shared secret"), "in words: " + e.details());
        assertFalse(e.details().toString().contains(FakeServerApi.made("secret")));
    }

    @Test
    void theFormAndTheServerRefuseWhereTheProblemIs() {
        String ada = session("ada");
        int before = FakeServerApi.NAS_WRITES.size();
        String page = post(ada).formParam("entry", "bad name").formParam("address", "").formParam("tacacs", "off")
                .formParam("idleTimeout", "soon").when().post("/vservers/harbour/nas/new").then().statusCode(200)
                .extract().asString();
        assertTrue(page.contains("letters, digits, - and _") && page.contains("required, unless it is known by its certificate")
                && page.contains("whole minutes or hours"), page);
        assertEquals(before, FakeServerApi.NAS_WRITES.size(), "nothing sent");
        page = post(ada).formParam("entry", "sw-x").formParam("address", "nope").formParam("tacacs", "off")
                .when().post("/vservers/harbour/nas/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("expected an IPv4 address or CIDR range") && page.contains("value=\"nope\""), page);
        page = post(ada).formParam("entry", "hotel").formParam("address", "10.0.0.9").formParam("tacacs", "off")
                .when().post("/vservers/harbour/nas/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("NAS entry hotel exists already."), page);
        String cert = postWithoutUdp(ada).formParam("entry", "ap-by-cert").formParam("address", "").formParam("tacacs", "off")
                .formParam("radsec", "on").formParam("radsecIdentity", "ap.harbour.example")
                .when().post("/vservers/harbour/nas/new").then().statusCode(303).extract().header("Location");
        assertTrue(cert.endsWith("/nas/ap-by-cert/added"));
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.contains("\"radsec\":\"true\"") && sent.contains("\"radsec.identity\":\"ap.harbour.example\"")
                && sent.contains("\"generate\":\"\"") && !sent.contains("\"address\""), "known by its certificate, no secret: " + sent);
    }

    @Test
    void anEditKeepsWhatTheFormDoesNotShowAndMakesANewSecretOnlyWhenAsked() {
        FakeServerApi.NAS.put("pier-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.7.0.1", "virtual-server", "harbour", "coa.address", "10.7.0.1",
                        "auth.stores", "users"), Set.of("secret", "tacacs.key"), 300));
        String ada = session("ada");
        String form = get(ada, "/vservers/harbour/nas/pier-sw/edit");
        assertTrue(form.contains("value=\"10.7.0.1\"") && form.contains("name=\"version\" value=\"300\"")
                && form.contains("value=\"plain\" checked"), form);
        post(ada).formParam("version", "300").formParam("address", "10.7.0.2").formParam("tacacs", "tls")
                .formParam("confirmPassword", "ada") // TLS now: its key is removed, so the password
                .when().post("/vservers/harbour/nas/pier-sw/edit").then().statusCode(303)
                .header("Location", containsString("/vservers/harbour/nas?done=pier-sw"));
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.startsWith("PUT /nas-clients/pier-sw 300 "), sent);
        assertTrue(sent.contains("\"coa.address\":\"10.7.0.1\"") && sent.contains("\"auth.stores\":\"users\""), "kept: " + sent);
        assertTrue(sent.contains("\"tacacs.key\":null") && sent.contains("\"tacacs\":\"true\"") && sent.contains("\"generate\":\"\""),
                "TLS now: tacacs = true, the key goes, no new secret: " + sent);
        AuditEntry e = auditOf("pier-sw").getFirst();
        assertEquals("10.7.0.1 → 10.7.0.2", e.details().get("address"));
        assertEquals("removed", e.details().get("TACACS+ key"), "in words: " + e.details());
        assertTrue(get(ada, "/vservers/harbour/nas?done=pier-sw").contains("Saved pier-sw."));
        long version = FakeServerApi.NAS.get("pier-sw").version();
        post(ada).formParam("version", Long.toString(version)).formParam("address", "10.7.0.2").formParam("tacacs", "tls")
                .formParam("newSecret", "on").formParam("confirmPassword", "ada") // replacing its secret: the password
                .when().post("/vservers/harbour/nas/pier-sw/edit").then().statusCode(303)
                .header("Location", containsString("/vservers/harbour/nas/pier-sw/added"));
        assertTrue(FakeServerApi.NAS_WRITES.getLast().contains("\"generate\":\"secret\""));
        assertTrue(get(ada, "/vservers/harbour/nas/pier-sw/added").contains(FakeServerApi.made("secret")));
        assertEquals("replaced", auditOf("pier-sw").getFirst().details().get("shared secret"));
        String stale = post(ada).formParam("version", "300").formParam("address", "10.7.0.3").formParam("tacacs", "tls")
                .when().post("/vservers/harbour/nas/pier-sw/edit").then().statusCode(200).extract().asString();
        assertTrue(stale.contains("Someone changed pier-sw while you were editing it") && stale.contains("value=\"10.7.0.3\""), stale);
    }

    @Test
    void deleteNeedsThePassword() {
        FakeServerApi.NAS.put("old-ap", new FakeServerApi.NasRow(
                Map.of("address", "10.6.0.1", "virtual-server", "harbour"), Set.of("secret"), 400));
        String ada = session("ada");
        assertTrue(get(ada, "/vservers/harbour/nas/old-ap/delete").contains("Delete old-ap?"));
        String wrong = post(ada).formParam("version", "400").formParam("password", "x")
                .when().post("/vservers/harbour/nas/old-ap/delete").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right."));
        assertTrue(FakeServerApi.NAS.containsKey("old-ap"));
        post(ada).formParam("version", "400").formParam("password", "ada")
                .when().post("/vservers/harbour/nas/old-ap/delete").then().statusCode(303)
                .header("Location", containsString("/vservers/harbour/nas?deleted=old-ap"));
        assertFalse(FakeServerApi.NAS.containsKey("old-ap"));
        assertEquals("DELETE /nas-clients/old-ap 400 ", FakeServerApi.NAS_WRITES.getLast());
        assertEquals(AuditEntry.Kind.DELETE, auditOf("old-ap").getFirst().kind());
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/default/nas/old-ap/delete").then().statusCode(404);
    }

    @Test
    void theFormOffersWhatItsVirtualServerListensOnDtlsAndTcpIncluded() {
        FakeServerApi.put("reefnoudp", Map.of("radsec.port", "22104", "dtls.port", "22105", "tcp.auth.port", "22106",
                "tcp.accounting.port", "22107", "tacacs.plain.port", "22108"));
        String ada = session("ada");
        String form = get(ada, "/vservers/reefnoudp/nas/new");
        assertTrue(form.contains("has no RADIUS over UDP") && !form.contains("RADIUS over UDP <span class=\"muted\">"),
                "no UDP offered: " + form);
        assertTrue(form.contains("name=\"dtls\"") && form.contains("name=\"tcp\"") && form.contains("value=\"plain\"")
                && !form.contains("value=\"tls\""), "DTLS, TCP and plain TACACS+, as it listens: " + form);
        assertTrue(form.contains("Plain TCP is not encrypted") && form.contains("radius/dtls</span> (RFC 7360)"));
        post(ada).formParam("entry", "reef-ap").formParam("address", "").formParam("tacacs", "off")
                .formParam("dtls", "on").formParam("dtlsIdentity", "ap.reef.example")
                .when().post("/vservers/reefnoudp/nas/new").then().statusCode(303);
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.contains("\"dtls\":\"true\"") && sent.contains("\"dtls.identity\":\"ap.reef.example\"")
                && sent.contains("\"generate\":\"\""), "by certificate over DTLS, no secret: " + sent);
        String added = get(ada, "/vservers/reefnoudp/nas/reef-ap/added");
        assertTrue(added.contains("No secret was made") && !added.contains("shown once")
                && added.contains("radius/dtls (RFC 7360)") && !added.contains("accounting port"), added);
        String refused = post(ada).formParam("entry", "reef-tls").formParam("address", "10.5.0.1").formParam("tacacs", "tls")
                .when().post("/vservers/reefnoudp/nas/new").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("a transport its virtual server does not listen on"), refused);
        String cisco = post(ada).formParam("entry", "sw").formParam("address", "10.5.0.2").formParam("vendor", "cisco")
                .formParam("tacacs", "plain").when().post("/vservers/reefnoudp/nas/device").then().statusCode(200)
                .extract().asString();
        assertTrue(cisco.contains("tacacs server radiusward-a") && cisco.contains(" port 22108")
                && !cisco.contains("radius server radiusward-a"), "TACACS+ with its port, no UDP: " + cisco);
    }

    @Test
    void aTacacsDeviceOverTlsCanBeKnownByItsCertificateAlone() {
        String ada = session("ada");
        postWithoutUdp(ada).formParam("entry", "core-tls").formParam("address", "").formParam("tacacs", "tls")
                .formParam("tacacsIdentity", "core.harbour.example")
                .when().post("/vservers/harbour/nas/new").then().statusCode(303);
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.contains("\"tacacs\":\"true\"") && sent.contains("\"tacacs.identity\":\"core.harbour.example\"")
                && !sent.contains("\"address\"") && sent.contains("\"generate\":\"\""), sent);
        String form = get(ada, "/vservers/harbour/nas/new");
        assertTrue(form.contains("empty only for a device known by its certificate alone"), form);
    }

    @Test
    void aDeviceCanStayOffUdpAndThenGetsASecretOnlyForTcp() {
        String ada = session("ada");
        postWithoutUdp(ada).formParam("entry", "core-sw").formParam("address", "10.0.1.60").formParam("tacacs", "plain")
                .when().post("/vservers/harbour/nas/new").then().statusCode(303);
        String sent = FakeServerApi.NAS_WRITES.getLast();
        assertTrue(sent.contains("\"udp\":\"false\"") && sent.contains("\"generate\":\"tacacs.key\""), sent);
        String none = postWithoutUdp(ada).formParam("entry", "lonely").formParam("address", "10.0.1.61")
                .formParam("tacacs", "off").when().post("/vservers/harbour/nas/new").then().statusCode(200)
                .extract().asString();
        assertTrue(none.contains("without RADIUS over UDP: tick another transport it uses"), none);
    }

    @Test
    void aTickedUdpWithoutAnAddressIsRefusedRatherThanDropped() {
        String ada = session("ada");
        String page = post(ada).formParam("entry", "ap-udp-cert").formParam("address", "").formParam("tacacs", "off")
                .formParam("radsec", "on").formParam("radsecIdentity", "ap.harbour.example")
                .when().post("/vservers/harbour/nas/new").then().statusCode(200).extract().asString();
        assertTrue(page.contains("RADIUS over UDP comes from an address: enter its address, or untick RADIUS over UDP"),
                page);
    }

    @Test
    void editingAClientSpeaksOfItsSettingsNowNotOfAddingIt() {
        FakeServerApi.NAS.put("quay-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.7.1.1", "vendor", "cisco", "virtual-server", "harbour"), Set.of("secret"), 5));
        String ada = session("ada");
        String edit = get(ada, "/vservers/harbour/nas/quay-sw/edit");
        assertTrue(edit.contains("name=\"entry\" value=\"quay-sw\"") && edit.contains("its secrets stay as they are")
                && edit.contains("key &lt;its current secret&gt;") && !edit.contains("after adding it"),
                "the device panel while editing: " + edit);
        String part = post(ada).formParam("entry", "quay-sw").formParam("editing", "on").formParam("address", "10.7.1.2")
                .formParam("vendor", "cisco").formParam("tacacs", "off").formParam("udp", "on")
                .when().post("/vservers/harbour/nas/device").then().statusCode(200).extract().asString();
        assertTrue(part.contains("! on quay-sw") && part.contains("its secrets stay as they are"),
                "after a change: its name, not <this NAS client>: " + part);
        assertTrue(edit.contains("<div id=\"nas-changes\" class=\"auth-changes\"><span class=\"muted\">Nothing changes yet.")
                && edit.contains("hx-post=\"/vservers/harbour/nas/quay-sw/changes\""), "what changes, in its save bar");
        String changes = post(ada).formParam("address", "10.7.1.2").formParam("vendor", "aruba").formParam("tacacs", "off")
                .formParam("udp", "on").formParam("newSecret", "on")
                .when().post("/vservers/harbour/nas/quay-sw/changes").then().statusCode(200).extract().asString();
        FakeServerApi.NAS.put("plain-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.7.1.9", "virtual-server", "harbour"), Set.of("secret"), 2));
        String vendor = post(ada).formParam("address", "10.7.1.9").formParam("vendor", "aruba").formParam("tacacs", "off")
                .formParam("udp", "on").when().post("/vservers/harbour/nas/plain-sw/changes").then().statusCode(200)
                .extract().asString();
        assertTrue(vendor.contains(": default → aruba") && !vendor.contains("none"), "no vendor is default: " + vendor);
        assertTrue(changes.contains("<span class=\"badge warn\">password</span> saving asks for your password"),
                "the save bar says the password will be asked: " + changes);
        assertTrue(changes.contains(": 10.7.1.1 → 10.7.1.2") && changes.contains(": cisco → aruba")
                && changes.contains("a new one, shown once"), "from what to what, and the new secret: " + changes);
        String ask = post(ada).formParam("version", "5").formParam("address", "10.7.1.2").formParam("vendor", "cisco")
                .formParam("tacacs", "off").formParam("udp", "on").formParam("newSecret", "on")
                .formParam("accessMessageAuthenticator", "required")
                .when().post("/vservers/harbour/nas/quay-sw/edit").then().statusCode(200).extract().asString();
        assertTrue(ask.contains("One more step: your password.") && ask.contains("Confirm and save")
                && ask.contains("value=\"10.7.1.2\""), "replacing its secret asks, the edits kept: " + ask);
        int writes = FakeServerApi.WRITES.size();
        String wrong = post(ada).formParam("version", "5").formParam("address", "10.7.1.2").formParam("vendor", "cisco")
                .formParam("tacacs", "off").formParam("udp", "on").formParam("newSecret", "on")
                .formParam("accessMessageAuthenticator", "required").formParam("confirmPassword", "not-it")
                .when().post("/vservers/harbour/nas/quay-sw/edit").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.WRITES.size() == writes,
                "a wrong one: nothing made");
        assertTrue(audit.recent(20).stream().anyMatch(x -> x.sentence().startsWith("Wrong password when confirming to"
                + " replace the shared secret of NAS client quay-sw")), "and logged as such");
        post(ada).formParam("version", "5").formParam("address", "10.7.1.2").formParam("vendor", "cisco")
                .formParam("tacacs", "off").formParam("udp", "on").formParam("newSecret", "on")
                .formParam("accessMessageAuthenticator", "required").formParam("confirmPassword", "ada")
                .when().post("/vservers/harbour/nas/quay-sw/edit").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("/vservers/harbour/nas/quay-sw/added?changed=secret"));
        String added = get(ada, "/vservers/harbour/nas/quay-sw/added?changed=secret");
        assertTrue(audit.recent(30).stream().anyMatch(x -> x.sentence().startsWith("Changed NAS client quay-sw:")
                && x.sentence().contains("10.7.1.1 → 10.7.1.2")), "the audit line says from what to what");
        assertTrue(added.contains("quay-sw has a new shared secret") && added.contains("The old one stopped working"),
                added);
        String first = get(ada, "/vservers/harbour/nas/quay-sw/added?changed=first");
        assertTrue(first.contains("quay-sw has its shared secret now") && !first.contains("The old one stopped working"),
                "a first secret replaces nothing: " + first);
    }

    /** Add NAS client: one Add button, in the save bar; "On the device" also a line in it, for a narrow screen. */
    @Test
    void theFormHasOneAddButtonAndTheDevicePanelInTheSaveBar() {
        String page = get(session("ada"), "/vservers/harbour/nas/new");
        assertEquals(1, page.split(">Add NAS client</button>", -1).length - 1, "one Add button: " + page);
        assertTrue(page.contains("<div class=\"save-bar nas-save-bar\">")
                && page.contains("<details class=\"vs-preview-strip\" data-copy-from=\"nas-device-box\">"),
                "the save bar, with the device panel's line in it");
    }

    /** Saving with nothing changed sends nothing and records nothing; a first secret asks for no password. */
    @Test
    void nothingChangedNothingSavedAndAFirstSecretAsksNoPassword() {
        FakeServerApi.NAS.put("calm-sw", new FakeServerApi.NasRow(
                Map.of("address", "10.7.2.1", "vendor", "cisco", "virtual-server", "harbour"), Set.of("secret"), 3));
        String ada = session("ada");
        int writes = FakeServerApi.WRITES.size();
        post(ada).formParam("version", "3").formParam("address", "10.7.2.1").formParam("vendor", "cisco")
                .formParam("tacacs", "off").formParam("udp", "on")
                .when().post("/vservers/harbour/nas/calm-sw/edit").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("/vservers/harbour/nas?unchanged=calm-sw"));
        assertEquals(writes, FakeServerApi.WRITES.size(), "nothing sent");
        assertTrue(audit.recent(20).stream().noneMatch(x -> x.sentence().startsWith("Changed NAS client calm-sw")),
                "nothing recorded");
        assertTrue(get(ada, "/vservers/harbour/nas?unchanged=calm-sw").contains("Nothing to save: calm-sw is as it was."));
        FakeServerApi.NAS.put("cert-ap", new FakeServerApi.NasRow(
                Map.of("dtls", "true", "dtls.identity", "ap.example.org", "virtual-server", "harbour"), Set.of(), 4));
        String page = post(ada).formParam("version", "4").formParam("address", "10.7.2.9").formParam("vendor", "")
                .formParam("tacacs", "off").formParam("udp", "on").formParam("dtls", "on")
                .formParam("dtlsIdentity", "ap.example.org")
                .when().post("/vservers/harbour/nas/cert-ap/edit").then().extract().asString();
        assertTrue(!page.contains("One more step: your password."), "a first secret cuts no device off: " + page);
    }

    /** Both kinds of secret: a box for each; replacing the key alone asks for the password for the key. */
    @Test
    void aClientWithBothSecretsHasABoxForEach() {
        FakeServerApi.NAS.put("dual-sw", new FakeServerApi.NasRow(Map.of("address", "10.7.3.1", "virtual-server", "harbour"),
                Set.of("secret", "tacacs.key"), 6));
        String ada = session("ada");
        String edit = get(ada, "/vservers/harbour/nas/dual-sw/edit");
        assertTrue(edit.contains("name=\"newSecret\" value=\"on\"> Make a new shared secret</label>")
                && edit.contains("name=\"newKey\" value=\"on\"> Make a new TACACS+ key</label>"), "two boxes: " + edit);
        String ask = post(ada).formParam("version", "6").formParam("address", "10.7.3.1").formParam("tacacs", "plain")
                .formParam("udp", "on").formParam("newKey", "on").formParam("confirmPassword", "not-it")
                .when().post("/vservers/harbour/nas/dual-sw/edit").then().statusCode(200).extract().asString();
        assertTrue(ask.contains("That password or code is not right."), ask);
        assertTrue(audit.recent(20).stream().anyMatch(x -> x.sentence().startsWith("Wrong password when confirming to"
                + " replace the TACACS+ key of NAS client dual-sw")), "the key alone, named as such");
    }

    /** Removing a secret (its transports unticked) asks for the password too: the device is cut off just the same. */
    @Test
    void removingASecretAsksForThePassword() {
        FakeServerApi.NAS.put("drop-sw", new FakeServerApi.NasRow(Map.of("address", "10.7.4.1", "tcp", "true",
                "virtual-server", "harbour"), Set.of("secret"), 7));
        String ada = session("ada");
        int writes = FakeServerApi.NAS_WRITES.size();
        io.restassured.response.Response r = postWithoutUdp(ada).formParam("version", "7").formParam("address", "10.7.4.1")
                .formParam("tacacs", "plain").when().post("/vservers/harbour/nas/drop-sw/edit");
        assertEquals(200, r.statusCode(), "went to " + r.header("Location"));
        String ask = r.asString();
        assertTrue(ask.contains("One more step: your password.") && FakeServerApi.NAS_WRITES.size() == writes,
                "UDP and TCP unticked: the shared secret goes, so it asks first: " + ask);
        postWithoutUdp(ada).formParam("version", "7").formParam("address", "10.7.4.1").formParam("tacacs", "plain")
                .formParam("confirmPassword", "ada").when().post("/vservers/harbour/nas/drop-sw/edit").then()
                .statusCode(303);
        assertTrue(audit.recent(20).stream().anyMatch(x -> x.sentence().equals("Confirmed the password to remove the"
                + " shared secret of NAS client drop-sw of virtual server harbour")), "named in the audit log");
    }

    /** A right password starts the count of wrong ones over: scattered typos over a day do not add up. */
    @Test
    void aRightPasswordStartsTheWrongCountOver() {
        FakeServerApi.NAS.put("count-sw", new FakeServerApi.NasRow(Map.of("address", "10.7.5.1", "virtual-server", "harbour"),
                Set.of("secret"), 8));
        String ada = session("ada");
        java.util.function.Function<String, Integer> tryWith = pw -> post(ada).formParam("version",
                Long.toString(FakeServerApi.NAS.get("count-sw").version())).formParam("address", "10.7.5.1")
                .formParam("tacacs", "off").formParam("newSecret", "on").formParam("confirmPassword", pw)
                .when().post("/vservers/harbour/nas/count-sw/edit").then().extract().statusCode();
        assertEquals(200, tryWith.apply("wrong-1"));
        assertEquals(303, tryWith.apply("ada"), "the right one: saved");
        assertEquals(200, tryWith.apply("wrong-2"));
        String last = audit.recent(30).stream().filter(x -> x.sentence().startsWith("Wrong password when confirming to"
                + " replace the shared secret of NAS client count-sw")).findFirst().orElseThrow().sentence();
        assertTrue(last.endsWith("(1st try)"), "counted from the right one on: " + last);
        String device = postWithoutUdp(ada).formParam("entry", "count-sw").formParam("editing", "on")
                .formParam("address", "10.7.5.1").formParam("tacacs", "plain").when().post("/vservers/harbour/nas/device")
                .then().extract().asString();
        assertTrue(device.contains("a secret it uses is removed") && !device.contains("its secrets stay as they are"),
                "UDP unticked: the shared secret goes, and the device panel says so: " + device);
    }
}
