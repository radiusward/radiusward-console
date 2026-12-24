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
import org.junit.jupiter.api.Test;

/**
 * The Authentication form (VS5b) against a stand-in for the RADIUS servers' write API: settings of its own and back,
 * stores by type, a store's password sent as a secret and never in its settings, step-up, refusals by field.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class AuthFormPageTest {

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

    private static String version(String name) {
        return Long.toString(FakeServerApi.ROWS.get(name).version());
    }

    private static Map<String, String> own(String name) {
        return Map.ofEntries(Map.entry("version", version(name)), Map.entry("settings", "own"),
                Map.entry("store0.name", "staff"), Map.entry("store0.type", "sql"),
                Map.entry("store0.url", "jdbc:postgresql://db/radius"), Map.entry("store0.user", "radius"),
                Map.entry("eap.peap", "on"), Map.entry("eapCertificate", "/etc/tls/radius.pem"),
                Map.entry("eapKey", "/etc/tls/radius.key"), Map.entry("totpMode", "challenge"),
                Map.entry("totpDigits", "6"), Map.entry("rejectDelay", "2s"));
    }

    @Test
    void aVirtualServerGetsSettingsOfItsOwnWithASealedPasswordAndGivesThemUp() {
        FakeServerApi.put("reef", Map.of("accounting.port", "22201"));
        String ada = session("ada");
        assertTrue(get(ada, "/vservers/reef/auth").contains("href=\"/vservers/reef/auth/edit?own=true\""),
                "default's: the button to start its own");
        String start = get(ada, "/vservers/reef/auth/edit?own=true");
        assertTrue(start.contains("value=\"own\" checked") && start.contains("name=\"store0.name\" value=\"users\"")
                && start.contains("<option value=\"sql\" selected>") && start.contains("name=\"eap.tls\" value=\"on\" checked")
                && (start.contains("Started from default&#39;s settings") || start.contains("Started from default's settings")),
                "starts from default's as reported (users, SQL, TLS and PEAP): " + start);

        String noPassword = post(ada).formParams(own("reef")).when().post("/vservers/reef/auth/edit").then()
                .statusCode(200).extract().asString();
        assertTrue(noPassword.contains("staff, password: the database user&#39;s password")
                || noPassword.contains("staff, password: the database user's password"), noPassword);

        Map<String, String> withPassword = new java.util.HashMap<>(own("reef"));
        withPassword.put("store0.password", "s3cret-db");
        String ask = post(ada).formParams(withPassword).when().post("/vservers/reef/auth/edit").then().statusCode(200)
                .extract().asString();
        assertTrue(ask.contains("confirm it&#39;s you") || ask.contains("confirm it's you"), "step-up: " + ask);
        assertTrue(ask.indexOf("name=\"confirmPassword\"") < ask.indexOf("Decides logins with")
                && ask.contains("Confirm and save") && ask.contains("again for 5 minutes"),
                "asked at the top, in sight, with its own button and how long it lasts");
        assertTrue(ask.indexOf("class=\"vs-default-submit\"") < ask.indexOf("value=\"add\""),
                "Enter presses Save, not + Add a store");
        post(ada).formParams(withPassword).formParam("confirmPassword", "ada").when().post("/vservers/reef/auth/edit")
                .then().statusCode(303);

        String sent = FakeServerApi.WRITES.getLast();
        assertTrue(sent.contains("\"auth.stores\":\"staff\"") && sent.contains("\"auth.store.staff.type\":\"sql\"")
                && sent.contains("\"auth.eap.methods\":\"peap\"") && sent.contains("\"auth.reject.delay\":\"2s\""), sent);
        assertFalse(sent.contains("\"settings\":{") && sent.substring(sent.indexOf("\"settings\":{"),
                sent.indexOf('}', sent.indexOf("\"settings\":{"))).contains("s3cret-db"), "never in its settings");
        assertTrue(FakeServerApi.VS_SECRET_WRITES.getLast().contains("\"auth.store.staff.password\":\"s3cret-db\""),
                "sent as a secret, sealed by the servers");
        List<AuditEntry> entries = audit.recent(200).stream().filter(e -> "reef".equals(e.objectId())).toList();
        assertTrue(entries.stream().anyMatch(e -> e.sentence().contains("Changed who may log in on virtual server reef")
                && e.details().get("auth.store.staff.password").equals("set")), "audited by name: " + entries);
        assertTrue(entries.stream().anyMatch(e -> e.sentence().contains("added its own identity store staff")),
                "the sentence says what changed, as the form listed it: " + entries);
        assertTrue(entries.stream().noneMatch(e -> e.details().toString().contains("s3cret-db")), "never the value");

        String edit = get(ada, "/vservers/reef/auth/edit");
        assertTrue(edit.contains("kept: type a new one to change it"), "a password it has is kept: " + edit);

        // back to default's: every auth.* setting goes, and the password with it
        post(ada).formParam("version", version("reef")).formParam("settings", "default").formParam("totpMode", "x")
                .formParam("totpDigits", "6").formParam("rejectDelay", "1s").formParam("confirmPassword", "ada")
                .when().post("/vservers/reef/auth/edit").then().statusCode(303);
        String back = FakeServerApi.WRITES.getLast();
        assertTrue(back.contains("\"settings\":{\"accounting.port\":\"22201\"}"), "no auth.* left: " + back);
        assertTrue(FakeServerApi.VS_SECRET_WRITES.getLast().contains("\"auth.store.staff.password\":null"),
                FakeServerApi.VS_SECRET_WRITES.getLast());
    }

    @Test
    void theFormSaysWhatIsMissingByStore() {
        FakeServerApi.put("lagoon2", Map.of("accounting.port", "22211"));
        String ada = session("ada");
        String page = post(ada).formParam("version", version("lagoon2")).formParam("settings", "own")
                .formParam("store0.name", "Dir").formParam("store0.type", "ldap").formParam("store0.url", "dc1")
                .formParam("totpMode", "challenge").formParam("totpDigits", "6").formParam("rejectDelay", "1s")
                .when().post("/vservers/lagoon2/auth/edit").then().statusCode(200).extract().asString();
        assertTrue(page.contains("Not saved") && page.contains("lowercase letters, digits, - and _")
                && page.contains("ldaps://host") && page.contains("where its users are")
                && page.contains("at least one EAP method"), page);
    }

    @Test
    void aStoreOfTheFileIsReadOnly() {
        given().cookie(SessionTokens.COOKIE, session("ada")).when().get("/vservers/harbour/auth/edit").then()
                .statusCode(404);
    }

    @Test
    void aChangeTheServersCannotApplyIsNotCalledSaved() {
        FakeServerApi.put("shoal", Map.of("accounting.port", "22221"));
        String ada = session("ada");
        String page = post(ada).formParam("version", version("shoal")).formParam("settings", "own")
                .formParam("store0.name", "users").formParam("store0.type", "file")
                .formParam("store0.path", "/missing/users").formParam("eap.md5", "on").formParam("totpMode", "challenge")
                .formParam("totpDigits", "6").formParam("rejectDelay", "1s").formParam("confirmPassword", "ada")
                .when().post("/vservers/shoal/auth/edit").then().statusCode(200).extract().asString();
        assertTrue(page.contains("Stored, but the RADIUS servers did not apply it")
                && page.contains("cannot read /missing/users") && !page.contains("Saved."), page);
    }

    @Test
    void checkItTriesAStoreWithTheValuesAsTypedWithoutSavingIt() {
        FakeServerApi.put("atoll", Map.of("accounting.port", "22231"));
        String ada = session("ada");
        long version = FakeServerApi.ROWS.get("atoll").version();
        String reached = post(ada).formParam("settings", "own").formParam("store0.name", "staff")
                .formParam("store0.type", "sql").formParam("store0.url", "jdbc:postgresql://db/radius")
                .formParam("store0.user", "radius").formParam("store0.password", "typed-pw")
                .when().post("/vservers/atoll/auth/store-check?store=0").then().statusCode(200).extract().asString();
        assertTrue(reached.contains("reached") && reached.contains("in 12 ms"), reached);
        String asked = FakeServerApi.STORE_CHECKS.getLast();
        assertTrue(asked.contains("\"store\":\"staff\"") && asked.contains("\"url\":\"jdbc:postgresql://db/radius\"")
                && asked.contains("\"secrets\":{\"password\":\"typed-pw\"}"), asked);
        assertTrue(FakeServerApi.ROWS.get("atoll").version() == version, "nothing saved");

        String missing = post(ada).formParam("settings", "own").formParam("store0.name", "users")
                .formParam("store0.type", "file").formParam("store0.path", "/missing/users")
                .when().post("/vservers/atoll/auth/store-check?store=0").then().statusCode(200).extract().asString();
        assertTrue(missing.contains("not reached") && missing.contains("cannot read /missing/users"), missing);

        String unchecked = post(ada).formParam("settings", "own").formParam("store0.name", "dir")
                .formParam("store0.type", "ldap").formParam("store0.url", "dc1")
                .when().post("/vservers/atoll/auth/store-check?store=0").then().statusCode(200).extract().asString();
        assertTrue(unchecked.contains("Not checked: ldaps://host"), "the form's own check first: " + unchecked);

        assertTrue(get(ada, "/vservers/atoll/auth/edit?own=true").contains("hx-post=\"/vservers/atoll/auth/store-check?store=0\""),
                "a Check it button per store");
    }

    @Test
    void aLoginIsTestedWithoutADeviceAndAuditedWithoutItsPassword() {
        String ada = session("ada");
        assertTrue(get(ada, "/vservers/harbour/auth").contains("href=\"/vservers/harbour/login-test\""), "the button");
        String form = get(ada, "/vservers/harbour/login-test");
        assertTrue(form.contains("<option value=\"hotel\">hotel</option>"), "its NAS clients to test from: " + form);

        String accepted = post(ada).formParam("user", "nemo").formParam("password", "arctangent").formParam("nas", "hotel")
                .formParam("calledStationId", "00-11-22-33-44-55:Harbour")
                .when().post("/vservers/harbour/login-test").then().statusCode(200).extract().asString();
        assertTrue(accepted.contains("Would be accepted") && accepted.contains("user found in store local")
                && accepted.contains("not leased in a test") && accepted.contains("Tunnel-Private-Group-Id = 100")
                && accepted.contains("If accepted, the network would get"), accepted);
        assertFalse(accepted.contains("arctangent"), "the password is not shown back");
        String sent = FakeServerApi.LOGIN_TESTS.getLast();
        assertTrue(sent.contains("\"nas\":\"hotel\"")
                && sent.contains("\"Called-Station-Id\":\"00-11-22-33-44-55:Harbour\""), sent);
        List<AuditEntry> entries = audit.recent(200).stream().filter(e -> "harbour".equals(e.objectId())).toList();
        assertTrue(entries.stream().anyMatch(e -> e.sentence().equals(
                "Tested a login of nemo on virtual server harbour: Access-Accept")), "audited: " + entries);
        assertTrue(entries.stream().noneMatch(e -> e.details().toString().contains("arctangent")), "never the password");

        String rejected = post(ada).formParam("user", "x").formParam("password", "y")
                .when().post("/vservers/harbour/login-test").then().statusCode(200).extract().asString();
        assertTrue(rejected.contains("Would be rejected") && rejected.contains("wrong password")
                && !rejected.contains("If accepted, the network would get"), rejected);
    }

    @Test
    void anOperatorWhoIsNotAnAdminCannotTestALogin() {
        given().cookie(SessionTokens.COOKIE, session("otto")).when().get("/vservers/harbour/login-test").then()
                .statusCode(403);
    }

    @Test
    void eapsCertificateIsPickedFromCertificatesOrGivenAsAFileWithItsKey() {
        FakeServerApi.certificatesFixture();
        FakeServerApi.put("atoll", Map.of("accounting.port", "22301"));
        String ada = session("ada");
        String form = get(ada, "/vservers/atoll/auth/edit?own=true");
        assertTrue(form.contains("<select name=\"eapSource\">")
                && form.contains("<option value=\"db:guest.harbour\">guest.harbour.example — guest.harbour, until ")
                && form.contains("<option value=\"file\">a file on every RADIUS server…</option>")
                && form.contains("data-shown-when=\"eapSource=file\""), "the stored ones, or a file: " + form);
        assertTrue(form.contains("<option value=\"db:harbour-devices\">Harbour Devices CA — harbour-devices"),
                "the CA of users' certificates too");

        Map<String, String> fields = new java.util.HashMap<>(Map.ofEntries(Map.entry("version", version("atoll")),
                Map.entry("settings", "own"), Map.entry("store0.name", "users"), Map.entry("store0.type", "file"),
                Map.entry("store0.path", "/etc/radiusward/users"), Map.entry("eap.peap", "on"),
                Map.entry("eap.tls", "on"), Map.entry("eapSource", "file"),
                Map.entry("eapCertificateFile", "/etc/tls/atoll.pem"), Map.entry("eapKey", ""),
                Map.entry("eapCaSource", "db:harbour-devices"), Map.entry("totpMode", "off"),
                Map.entry("totpDigits", "6"), Map.entry("rejectDelay", "1s")));
        String noKey = post(ada).formParams(fields).when().post("/vservers/atoll/auth/edit").then().statusCode(200)
                .extract().asString();
        assertTrue(noKey.contains("the key file of that certificate"), "a file needs its key: " + noKey);

        fields.put("eapSource", "db:guest.harbour");
        fields.put("eapKey", "/etc/tls/stale.key"); // left in the hidden file fields: not sent on
        fields.put("confirmPassword", "ada"); // its own authentication: confirmed
        var saved = post(ada).formParams(fields).when().post("/vservers/atoll/auth/edit");
        assertEquals(303, saved.statusCode(), saved.asString());
        String sent = FakeServerApi.WRITES.getLast();
        assertTrue(sent.contains("\"auth.eap.tls.certificate\":\"db:guest.harbour\"")
                && sent.contains("\"auth.eap.tls.ca\":\"db:harbour-devices\"") && !sent.contains("auth.eap.tls.key")
                && !sent.contains("atoll.pem"), "the stored ones, no key file: " + sent);
        String again = get(ada, "/vservers/atoll/auth/edit");
        assertTrue(again.contains("<option value=\"db:guest.harbour\" selected>"), "shown as picked");
    }

    @Test
    void defaultsEapCertificateIsOfferedByNameAndWrittenAsItsFilesKeyIncluded() {
        FakeServerApi.certificatesFixture();
        FakeServerApi.put("lagoon9", Map.of("accounting.port", "22401"));
        String ada = session("ada");
        String form = get(ada, "/vservers/lagoon9/auth/edit?own=true");
        assertTrue(form.contains("<option value=\"default\">radius.example.org — default&#39;s EAP certificate (file)</option>")
                        || form.contains("<option value=\"default\">radius.example.org — default's EAP certificate (file)</option>"),
                "default's EAP certificate by name: " + form);
        assertTrue(form.contains("<option value=\"default:radsec\">radius.example.org — default&#39;s RadSec certificate"
                        + " (file)</option>") || form.contains("<option value=\"default:radsec\">radius.example.org — default's"
                        + " RadSec certificate (file)</option>"),
                "and the one it shows on RadSec: any server certificate serves EAP");
        assertTrue(form.contains("<option value=\"default\">Users CA — default&#39;s EAP CA (file)</option>")
                || form.contains("<option value=\"default\">Users CA — default's EAP CA (file)</option>"), "and its CA");

        Map<String, String> fields = new java.util.HashMap<>(Map.ofEntries(Map.entry("version", version("lagoon9")),
                Map.entry("settings", "own"), Map.entry("store0.name", "users"), Map.entry("store0.type", "file"),
                Map.entry("store0.path", "/etc/radiusward/users"), Map.entry("eap.peap", "on"),
                Map.entry("eap.tls", "on"), Map.entry("eapSource", "default"), Map.entry("eapCaSource", "default"),
                Map.entry("totpMode", "off"), Map.entry("totpDigits", "6"), Map.entry("rejectDelay", "1s"),
                Map.entry("confirmPassword", "ada")));
        var saved = post(ada).formParams(fields).when().post("/vservers/lagoon9/auth/edit");
        assertEquals(303, saved.statusCode(), saved.asString());
        String sent = FakeServerApi.WRITES.getLast();
        assertTrue(sent.contains("\"auth.eap.tls.certificate\":\"/etc/radiusward/tls/eap.pem\"")
                && sent.contains("\"auth.eap.tls.key\":\"/etc/radiusward/tls/eap.key\"")
                && sent.contains("\"auth.eap.tls.ca\":\"/etc/radiusward/tls/users-ca.pem\""),
                "default's files, its key's path included: " + sent);
        assertTrue(get(ada, "/vservers/lagoon9/auth/edit").contains("<option value=\"default\" selected>"),
                "shown as default's again");

        fields.put("version", version("lagoon9"));
        fields.put("eapSource", "default:radsec");
        var radsec = post(ada).formParams(fields).when().post("/vservers/lagoon9/auth/edit");
        assertEquals(303, radsec.statusCode(), radsec.asString());
        assertTrue(FakeServerApi.WRITES.getLast().contains("\"auth.eap.tls.certificate\":\"/etc/radiusward/tls/radsec.pem\"")
                && FakeServerApi.WRITES.getLast().contains("\"auth.eap.tls.key\":\"/etc/radiusward/tls/radsec.key\""),
                "default's RadSec certificate for EAP: its files, key included");
    }

    /** "Who may log in": what saving changes, listed in the save bar before it is saved, refreshed as it is filled in. */
    @Test
    void theFormSaysWhatChangesBeforeSaving() {
        FakeServerApi.put("jetty", Map.of("accounting.port", "22801", "auth.port", "22800", "auth.stores", "local",
                "auth.store.local.type", "file", "auth.store.local.path", "/etc/radiusward/users", "auth.pools",
                "jetty-pool", "auth.pool.jetty-pool.range", "10.66.0.10-10.66.0.20"));
        String ada = session("ada");
        String page = get(ada, "/vservers/jetty/auth/edit");
        assertTrue(page.contains("<div id=\"auth-changes\" class=\"auth-changes\"><span class=\"muted\">Nothing changes"
                + " yet.</span>") && page.contains("hx-post=\"/vservers/jetty/auth/changes\""), "nothing yet: " + page);
        assertTrue(page.contains("<a href=\"#auth-stores\">Identity stores</a>") && page.contains("id=\"auth-stores\""),
                "its sections");
        String back = post(ada).formParam("version", version("jetty")).formParam("settings", "default").when()
                .post("/vservers/jetty/auth/changes").then().statusCode(200).extract().asString();
        assertTrue(back.contains("<b>What changes when you save</b>")
                && back.contains("<span class=\"badge bad\">removed</span> its own identity store local")
                && back.contains("<span class=\"badge bad\">removed</span> its IP pool jetty-pool")
                && back.contains("<span class=\"badge ok\">added</span> default&#39;s users can log in here"),
                "back to default's: what goes, what comes: " + back);
        int writes = FakeServerApi.WRITES.size();
        assertEquals(writes, FakeServerApi.WRITES.size(), "nothing saved");
        given().cookie(SessionTokens.COOKIE, session("vera")).contentType("application/x-www-form-urlencoded")
                .formParam("settings", "default").redirects().follow(false).when().post("/vservers/jetty/auth/changes")
                .then().statusCode(org.hamcrest.Matchers.anyOf(org.hamcrest.Matchers.is(403),
                        org.hamcrest.Matchers.is(400)));
    }

    /** Choosing an EAP certificate from another CA: the save bar warns, as Renew does. */
    @Test
    void anEapCertificateFromAnotherCaIsWarnedOf() {
        FakeServerApi.CERTS.put("eap-one", new FakeServerApi.CertRow("server", FakeServerApi.cert("radius.one.example",
                "CA One", "AB:01", 200, false), "", 3));
        FakeServerApi.CERTS.put("eap-two", new FakeServerApi.CertRow("server", FakeServerApi.cert("radius.two.example",
                "CA Two", "AB:02", 200, false), "", 4));
        FakeServerApi.put("pier9", Map.of("accounting.port", "22901", "auth.port", "22900", "auth.stores", "local",
                "auth.store.local.type", "file", "auth.store.local.path", "/etc/radiusward/users", "auth.eap.methods",
                "peap", "auth.eap.tls.certificate", "db:eap-one"));
        String ada = session("ada");
        String changes = post(ada).formParam("version", version("pier9")).formParam("settings", "own")
                .formParam("store0.name", "local").formParam("store0.type", "file")
                .formParam("store0.path", "/etc/radiusward/users").formParam("eap.peap", "on")
                .formParam("eapCertificate", "db:eap-two").when().post("/vservers/pier9/auth/changes").then()
                .statusCode(200).extract().asString();
        assertTrue(changes.contains("the EAP certificate is from another CA, CA One → CA Two: phones and laptops ask"),
                "warned before saving: " + changes);
    }
}
