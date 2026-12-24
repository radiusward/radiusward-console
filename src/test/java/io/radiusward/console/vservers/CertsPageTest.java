/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Certificates page (the mockup's certs.html, ADR 0076): the certificates of the configuration database and the
 * files alike, with what every RADIUS server serves; added, renewed and deleted here, a key sent once and never shown.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class CertsPageTest {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static final String PEM = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";
    private static final String KEY = "-----BEGIN PRIVATE KEY-----\nMIGHAgEA-the-key\n-----END PRIVATE KEY-----\n";

    @Inject
    AuditLog audit;

    @BeforeEach
    void fixture() {
        FakeServerApi.certificatesFixture();
    }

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

    private List<AuditEntry> auditOf(String name) {
        return audit.recent(500).stream().filter(e -> name.equals(e.objectId())).toList();
    }

    @Test
    void filesAndStoredCertificatesAreListedWithWhatEveryServerServes() {
        String otto = session("otto");
        String page = get(otto, "/certs");
        assertTrue(page.contains("href=\"/certs\"") && page.contains("Certificates"), "in the navigation");
        assertTrue(page.contains(">radius.example.org</a> <span class=\"badge\">file</span>")
                && page.contains(">guest.harbour.example</a> <span class=\"badge accent\">console</span>"),
                "a file's and a stored one, each marked: " + page);
        assertTrue(page.contains("<span class=\"badge bad\">9 days left</span>"), "expiring soon, in red");
        assertTrue(page.contains("<span class=\"badge bad\">renewal did not load</span>")
                && page.contains("server 2 still serves the previous one"),
                "server 2 kept the old one: said on the row");
        assertTrue(page.contains("<span class=\"badge ok\">same on all 2</span>"), "default's file: the same on both");
        assertTrue(page.contains(">Harbour Devices CA</a> <span class=\"badge accent\">console</span>")
                && page.contains(">Corp Device CA</a> <span class=\"badge\">file</span>"), "the trusted CAs");
        assertTrue(page.contains("<span class=\"badge warn\">CRL · next update in 1") // in 17 h or 18 h
                && page.contains("unreachable: logins refused (hard-fail)"), "revocation, its next update and fail mode");
        assertFalse(page.contains("+ Add server certificate"), "a viewer adds nothing");

        String harbour = get(otto, "/certs?vs=default");
        assertTrue(harbour.contains(">radius.example.org</a>") && !harbour.contains(">guest.harbour.example</a>"),
                "filtered by virtual server");
        String none = get(otto, "/certs?vs=staff-vpn");
        assertTrue(none.contains("staff-vpn uses no certificates") && none.contains("href=\"/vservers/staff-vpn/edit\""),
                "an empty state that says why and where");
    }

    @Test
    void oneOpenedBesideTheListShowsItsDetailsAndHowToRenewIt() {
        String otto = session("otto");
        String stored = get(otto, "/certs?selected=db:guest.harbour");
        assertTrue(stored.contains("<h2>guest.harbour.example</h2>") && stored.contains(FakeServerApi.GUEST_SHA),
                "its fingerprint: " + stored);
        assertTrue(stored.contains("server 1: ✓ serves it")
                && stored.contains("server 2: serves another one, BB:11:22:…; a change did not load: radsec.key: is not"
                        + " the key of the certificate"), "each server, the one that did not load said why");
        assertTrue(stored.contains("<a href=\"/vservers/harbour\">harbour</a> <span class=\"note\">· RadSec · DTLS"
                + " (radsec.certificate)</span>"), "the settings naming it");
        assertTrue(stored.contains("href=\"/certs/guest.harbour/pem\"") && stored.contains("An admin renews it here"),
                "a viewer downloads it; an admin renews it");
        assertTrue(stored.contains("-addext \"subjectAltName=DNS:guest.harbour.example\""),
                "a request with the name in the SAN");

        assertTrue(stored.contains("20 Dec 2026 10:00 <span"), "when it changed, in words");

        FakeServerApi.CERTS.put("lone", new FakeServerApi.CertRow("server", FakeServerApi.cert("lone.example",
                "Harbour Devices CA", "AB:01", 200, false), "", 41));
        assertFalse(get(otto, "/certs?selected=db:lone").contains("if Harbour Devices CA is an intermediate CA"),
                "issued by a root the servers know: no warning about an intermediate");
        FakeServerApi.CERTS.put("lone", new FakeServerApi.CertRow("server", FakeServerApi.cert("lone.example",
                "Unknown Issuing CA", "AB:02", 200, false), "", 42));
        assertTrue(get(otto, "/certs?selected=db:lone").contains("if Unknown Issuing CA is an intermediate CA"),
                "an issuer it does not know: said");

        String file = get(otto, "/certs?selected=/etc/radiusward/tls/radsec.pem");
        assertTrue(file.contains("Expires on ") && file.contains(", in 9 days."), "the expiry said: " + file);
        assertTrue(file.contains("<b>Kubernetes:</b>") && file.contains("replace <span class=\"mono\">/etc/radiusward/tls/radsec.pem</span>"),
                "a file's renewal: Kubernetes and Linux, with its path");

        String pem = given().cookie(SessionTokens.COOKIE, otto).when().get("/certs/guest.harbour/pem").then()
                .statusCode(200).extract().asString();
        assertTrue(pem.startsWith("-----BEGIN CERTIFICATE-----"), pem);
    }

    @Test
    void aCertificateIsCheckedAsItIsPastedAndAddedWithItsKeySentOnce() {
        String ada = session("ada");
        String form = get(ada, "/certs/new");
        assertTrue(form.contains("Add a server certificate") && form.contains("hx-post=\"/certs/check\""), form);
        String read = post(ada).formParam("kind", "server").formParam("pem", PEM).formParam("key", KEY)
                .when().post("/certs/check").then().statusCode(200).extract().asString();
        assertTrue(read.contains("CN=lounge.airport.example") && read.contains("Ready to save")
                && read.contains("Apple devices refuse"), "what the servers read, before saving: " + read);
        String refused = post(ada).formParam("kind", "server").formParam("pem", PEM).formParam("key", "WRONG KEY")
                .when().post("/certs/check").then().statusCode(200).extract().asString();
        assertTrue(refused.contains("The private key is not the key of CN=lounge.airport.example") && !refused.contains("Ready"),
                refused);

        String wrong = post(ada).formParam("kind", "server").formParam("name", "lounge").formParam("pem", PEM)
                .formParam("key", "WRONG KEY").when().post("/certs/new").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("is not the key of CN=lounge.airport.example") && !wrong.contains("WRONG KEY")
                && wrong.contains("Paste it again"), "refused where the problem is; the key not sent back: " + wrong);

        post(ada).formParam("kind", "server").formParam("name", "lounge").formParam("pem", PEM).formParam("key", KEY)
                .when().post("/certs/new").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("/certs?done=added&selected=db%3Alounge"));
        assertEquals(1, FakeServerApi.CERT_WRITES.stream().filter(w -> w.contains("MIGHAgEA-the-key")).count(),
                "the key goes to the servers once, in the write");
        AuditEntry e = auditOf("lounge").getFirst();
        assertEquals("Added server certificate lounge (lounge.airport.example)", e.sentence());
        assertEquals("server certificate", e.details().get("kind"));
        assertFalse(e.details().toString().contains("PRIVATE KEY") || e.details().toString().contains("the-key"),
                "never the key in the audit log: " + e.details());
        assertTrue(get(ada, "/certs?done=added&selected=db:lounge").contains("Added. To use it, choose it on a virtual server")
                && get(ada, "/certs?done=added&selected=db:lounge").contains("href=\"/vservers\">Virtual servers →</a>"));
    }

    @Test
    void aStoredCertificateIsRenewedUnderItsNameAndDeletedOnlyWhenNothingUsesIt() {
        String ada = session("ada");
        String form = get(ada, "/certs/guest.harbour/renew");
        assertTrue(form.contains("Renew guest.harbour") && form.contains("name=\"version\" value=\"5\""), form);
        String ask = post(ada).formParam("version", "5").formParam("pem", PEM).formParam("key", KEY)
                .when().post("/certs/guest.harbour/renew").then().statusCode(200).extract().asString();
        assertTrue(ask.contains("One more step: your password.") && ask.contains("Compared with the current one"),
                "renewing asks for the password, and compares the new one with the current: " + ask);
        assertTrue(ask.contains("The key you pasted is kept for this step") && !ask.contains(KEY.substring(30, 60)),
                "the key held on the server for the password step, never written into the page");
        post(ada).formParam("version", "5").formParam("pem", PEM).formParam("confirmPassword", "ada") // no key again
                .when().post("/certs/guest.harbour/renew").then().statusCode(303)
                .header("Location", org.hamcrest.Matchers.containsString("done=renewed"));
        String renewal = FakeServerApi.CERT_WRITES.getLast();
        assertTrue(renewal.startsWith("PUT guest.harbour ") && renewal.contains(KEY.substring(30, 60).replace("\n", "\\n")),
                "the key pasted before the password step is the one sent: " + renewal.substring(0, Math.min(120, renewal.length())));
        AuditEntry renewed = auditOf("guest.harbour").getFirst();
        assertTrue(renewed.sentence().startsWith("Renewed server certificate guest.harbour: valid until "),
                "the new expiry on the line itself: " + renewed.sentence());
        assertTrue(renewed.details().get("SHA-256").startsWith("AA:11:22:…"), renewed.details().toString());

        String stale = post(ada).formParam("version", "5").formParam("pem", PEM).formParam("key", KEY)
                .when().post("/certs/guest.harbour/renew").then().statusCode(200).extract().asString();
        assertTrue(stale.contains("Someone changed guest.harbour while you were renewing it"), stale);

        String inUse = get(ada, "/certs?selected=db:harbour-devices");
        assertFalse(inUse.contains("Delete harbour-devices"), "a CA a setting names offers no Delete");
        String refused = post(ada).formParam("version", "6").formParam("password", "ada")
                .when().post("/certs/harbour-devices/delete").then()
                .statusCode(303).extract().header("Location");
        assertTrue(java.net.URLDecoder.decode(refused, java.nio.charset.StandardCharsets.UTF_8)
                .contains("is in use: virtual-server.harbour.radsec.ca name it"), refused);

        FakeServerApi.CERTS.put("spare", new FakeServerApi.CertRow("ca", FakeServerApi.cert("Spare CA", "Spare CA",
                "EE:09", 400, true), "", 40));
        assertTrue(get(ada, "/certs?selected=db:spare").contains("href=\"/certs/spare/delete\">Delete spare…</a>")
                && !get(ada, "/certs?selected=db:spare").contains("data-confirm"), "a Delete page, not a browser dialog");
        String delete = get(ada, "/certs/spare/delete");
        assertTrue(delete.contains("<h1>Delete spare?</h1>") && delete.contains("no virtual server names it")
                && delete.contains("name=\"password\""), "what goes, and the password: " + delete);
        String wrong = post(ada).formParam("version", "40").formParam("password", "not-it")
                .when().post("/certs/spare/delete").then().statusCode(200).extract().asString();
        assertTrue(wrong.contains("That password or code is not right.") && FakeServerApi.CERTS.containsKey("spare"),
                "a wrong password deletes nothing");
        post(ada).formParam("version", "40").formParam("password", "ada").when().post("/certs/spare/delete").then()
                .statusCode(303)
                .header("Location", org.hamcrest.Matchers.endsWith("/certs?done=deleted&gone=spare&ca=true"));
        assertEquals("Deleted trusted CA spare", auditOf("spare").getFirst().sentence());
        String gone = get(ada, "/certs?done=deleted&gone=spare&ca=true");
        assertTrue(gone.contains("spare is deleted.") && !gone.contains("its key"), "a CA has no key to mention: " + gone);
    }

    @Test
    void aVirtualServerUsingDefaultsCertificateIsShownAmongItsUsersAndOnItsOwnPage() {
        FakeServerApi.put("quay3", Map.of("accounting.port", "22301", "radsec.port", "22304"));
        FakeServerApi.CERTS.put("soon-ca", new FakeServerApi.CertRow("ca", FakeServerApi.cert("Soon CA", "Soon CA",
                "EE:02", 20, true), "", 50));
        String otto = session("otto");
        String page = get(otto, "/certs");
        assertTrue(page.contains("as default&#39;s: quay3") || page.contains("as default's: quay3"),
                "quay3 presents default's RadSec certificate and trusts its CA: said under them: " + page);
        assertTrue(page.contains("<span class=\"badge warn\">20 days left</span><div class=\"muted cert-sub\">"),
                "an expiring CA flagged in the list, not only in its panel");
        String quay = get(otto, "/certs?vs=quay3");
        assertTrue(quay.contains(">radius.example.org</a>") && !quay.contains(">guest.harbour.example</a>"),
                "the filter finds what it inherits");

        String general = get(otto, "/vservers/quay3");
        assertTrue(general.contains("<b>RadSec and DTLS</b>: <a href=\"/certs?selected=%2Fetc%2Fradiusward%2Ftls%2Fradsec.pem\">"
                + "radius.example.org</a> <span class=\"badge bad\">9 days left</span>")
                && general.contains("<span class=\"note\">· default&#39;s</span>")
                        || general.contains("<span class=\"note\">· default's</span>"),
                "what it presents, read-only, with its expiry and where it comes from: " + general);
    }

    @Test
    void theSameCertificateStoredTwiceIsSaidInTheListThePanelAndBeforeSaving() {
        FakeServerApi.CERTS.put("guest-copy", new FakeServerApi.CertRow("server", FakeServerApi.cert(
                "guest.harbour.example", "Harbour Issuing CA", FakeServerApi.GUEST_SHA, 79, false), "", 60));
        String ada = session("ada");
        String page = get(ada, "/certs");
        assertTrue(page.contains("<span class=\"badge warn\">same as guest-copy</span>")
                && page.contains("<span class=\"badge warn\">same as guest.harbour</span>"), "both rows say so: " + page);
        assertTrue(get(ada, "/certs?selected=db:guest-copy").contains("The same certificate is stored as"),
                "the panel says what to do");
        FakeServerApi.CERTS.put("lounge-old", new FakeServerApi.CertRow("server", FakeServerApi.cert(
                "lounge.airport.example", "Airport Issuing CA", "FF:01", 330, false), "", 61));
        String read = post(ada).formParam("kind", "server").formParam("pem", PEM).formParam("key", KEY)
                .when().post("/certs/check").then().statusCode(200).extract().asString();
        assertTrue(read.contains("already stored as lounge-old: renew that one instead of adding it again"), read);
    }

    /** The servers' refusals in the page's words: a date as "1 Feb 2026", no doubled word. */
    @Test
    void refusalsReadAsThePageWrites() {
        Certificates.Check c = new Certificates.Check(false, java.util.List.of(
                new VirtualServerForm.Problem("pem", "CN=old.example expired on 2026-02-01T00:00:00Z"),
                new VirtualServerForm.Problem("pem", "certificate 2 (CN=x) did not issue certificate 1")),
                java.util.List.of(), false, java.util.List.of(), null);
        Certificates.Check r = CertificatesResource.readable(c);
        assertEquals("CN=old.example expired on 1 Feb 2026", r.refusals().get(0).message());
        String read = post(session("ada")).formParam("kind", "server").formParam("pem", PEM).formParam("key", KEY)
                .formParam("current", "guest.harbour").when().post("/certs/check").then().statusCode(200).extract()
                .asString();
        assertTrue(read.contains("Compared with the current one") && read.contains("Ready to renew"),
                "renewing: compared, and \"Ready to renew\", not \"to add\": " + read);
    }
}
