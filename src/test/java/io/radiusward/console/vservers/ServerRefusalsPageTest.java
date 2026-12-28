/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.post;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionTokens;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Virtual servers, NAS clients, certificates, realms and TACACS+ when the RADIUS servers refuse, fail or do not
 * answer: every page says so, nothing is called saved, and nothing is recorded as done.
 */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class ServerRefusalsPageTest {

    private static final String SILENT = "does not answer";

    @Inject
    AuditLog audit;

    @BeforeEach
    void fixture() {
        FakeCertificates.certificatesFixture();
        FakeCertificates.CERTS.put("spare", new FakeCertificates.CertRow("ca", FakeCertificates.cert("Spare CA",
                "Spare CA", "5A:01", 900, true), "", 40));
        FakeVirtualServers.put("ridge", Map.of("accounting.port", "23301", "auth.port", "23300", "catch-all.address",
                "198.51.100.64/28"));
        FakeVirtualServers.DRAINING.put("ridge", 23399);
    }

    @AfterEach
    void mended() {
        FakeServerApi.BROKEN.clear();
        FakeVirtualServers.ROWS.remove("ridge");
        FakeVirtualServers.DRAINING.remove("ridge");
        FakeVirtualServers.PREVIOUS_UNTIL.remove("ridge");
    }

    private static String text(String html) {
        return html.replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&");
    }

    /** What the admin reads after {@code r}: its page, or the problem the redirect carries and the page it leads to. */
    private static String said(String session, Response r, String what) {
        if (r.statusCode() == 200) {
            return text(r.asString());
        }
        assertEquals(303, r.statusCode(), what);
        String to = r.header("Location");
        URI u = URI.create(to);
        String page = given().urlEncodingEnabled(false).cookie(SessionTokens.COOKIE, session).when()
                .get(u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery())).then().statusCode(200)
                .extract().asString();
        return URLDecoder.decode(to, StandardCharsets.UTF_8) + "\n" + text(page);
    }

    @Test
    void noReadThatFailsBreaksAPageOrPassesInSilence() {
        // what each page reads and cannot do without
        Map<String, List<String>> readBy = Map.of(
                "GET /virtual-servers", List.of("/vservers", "/vservers/table", "/vservers/ridge"),
                "GET /certificates", List.of("/certs", "/certs/new"),
                "GET /loaded", List.of("/tacacs"),
                "GET /nas-clients", List.of("/nas", "/vservers/ridge/nas"),
                "GET /proxy", List.of("/realms"),
                "GET /pools", List.of("/realms"));
        Map<String, String> words = Map.of("", SILENT, "401 {}", "refused the token", "500 {\"error\":\"broken\"}",
                "answered 500", "200 <html>Sign in</html>", "is not their management API");
        String ada = session("ada");
        readBy.forEach((read, pages) -> words.forEach((answer, expected) -> {
            FakeServerApi.BROKEN.put(read, answer);
            for (String page : pages) {
                String html = text(get(ada, page));
                if (!page.equals("/certs/new")) { // a form: nothing of theirs on it
                    assertTrue(html.contains(expected), read + " " + answer + " " + page + ": " + html);
                }
            }
            FakeServerApi.BROKEN.clear();
        }));
        // and none of them, whatever it reads besides, answers with an error page
        for (String read : List.of("GET /virtual-servers", "GET /certificates", "GET /certificates/_loaded", "GET /loaded",
                "GET /nas-clients", "GET /proxy", "GET /pools", "GET /tacacs/rules", "GET /stores", "GET /sinks")) {
            for (String answer : List.of("", "404 {}", "500 {}", "200 <html>", "200")) {
                FakeServerApi.BROKEN.put(read, answer);
                for (String page : List.of("/vservers", "/vservers/new", "/vservers/harbour", "/vservers/harbour/nas",
                        "/vservers/harbour/auth", "/vservers/harbour/authz", "/vservers/harbour/acct", "/nas",
                        "/certs", "/realms", "/realms/new", "/realms/pools/new", "/tacacs", "/vservers/ridge/edit",
                        "/vservers/ridge/auth/edit", "/vservers/ridge/delete",
                        "/vservers/ridge/login-test")) {
                    int status = given().redirects().follow(false).cookie(SessionTokens.COOKIE, ada).when().get(page)
                            .statusCode();
                    assertTrue(status == 200 || (status == 303 || status == 404) && read.equals("GET /virtual-servers"),
                            read + " answers " + answer + ": " + page + " answered " + status);
                }
                FakeServerApi.BROKEN.clear();
            }
        }
    }

    @Test
    void aVirtualServerOrCertificateNobodyCouldReadIsNotCalledGone() {
        String ada = session("ada");
        for (String page : List.of("edit", "delete", "auth/edit", "login-test")) {
            FakeServerApi.BROKEN.put("GET /virtual-servers", "500 {}");
            Response r = given().redirects().follow(false).cookie(SessionTokens.COOKIE, ada).when()
                    .get("/vservers/ridge/" + page);
            assertTrue(said(ada, r, page).contains("answered 500"), "the list, which says why: " + page);
            FakeServerApi.BROKEN.clear();
            given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/nobody/" + page).then().statusCode(404);
        }
        FakeServerApi.BROKEN.put("GET /certificates", "");
        Response r = given().redirects().follow(false).cookie(SessionTokens.COOKIE, ada).when().get("/certs/spare/delete");
        assertTrue(said(ada, r, "delete").contains(SILENT));
        FakeServerApi.BROKEN.clear();
        given().cookie(SessionTokens.COOKIE, ada).when().get("/certs/nobody/delete").then().statusCode(404);

        FakeServerApi.BROKEN.put("GET /virtual-servers/ridge", "500 {}");
        for (String page : List.of("/realms/pools/lab/edit?vs=ridge", "/realms/pools/lab/delete?vs=ridge",
                "/realms/edit?vs=ridge&id=x", "/realms/delete?vs=ridge&id=x")) {
            String said = said(ada, given().redirects().follow(false).cookie(SessionTokens.COOKIE, ada).when().get(page), page);
            assertTrue(said.contains("answered 500") && !said.contains("is not one"), page + ": " + said);
        }
        FakeServerApi.BROKEN.clear();
        assertTrue(said(ada, given().redirects().follow(false).cookie(SessionTokens.COOKIE, ada).when()
                .get("/realms/pools/lab/edit?vs=ridge"), "lab").contains("Pool lab is not one of ridge's settings"));
    }

    @Test
    void whichCertificatesAreInUseIsNotGuessed() {
        String ada = session("ada");
        assertTrue(get(ada, "/certs").contains("not in use"), "spare is not");
        for (String read : List.of("GET /certificates/_loaded", "GET /virtual-servers")) {
            FakeServerApi.BROKEN.put(read, "500 {}");
            String page = text(get(ada, "/certs?selected=db:spare"));
            assertTrue(page.contains("Which certificates are in use is not fully known: The RADIUS server answered 500"),
                    page);
            assertFalse(page.contains("not in use"), read + ": not said of a certificate that may be: " + page);
            assertTrue(page.contains("guest.harbour"), "those stored are listed all the same");
            FakeServerApi.BROKEN.clear();
        }
    }

    /** A write: the button's address, its fields, and the request it makes of the servers. */
    private record Write(String request, String post, Map<String, String> fields) {}

    private static List<Write> writes() {
        String v = Long.toString(FakeVirtualServers.ROWS.get("ridge").version());
        Map<String, String> auth = new HashMap<>(Map.of("version", v, "settings", "own", "store0.name", "users",
                "store0.type", "file", "store0.path", "/etc/users", "eap.md5", "on", "totpMode", "challenge",
                "totpDigits", "6", "rejectDelay", "1s"));
        auth.put("confirmPassword", "ada");
        String s = "/vservers/ridge";
        return List.of(
                new Write("PUT /virtual-servers/ridge", s + "/auth/edit", auth),
                new Write("PUT /virtual-servers/ridge", s + "/edit", Map.of("version", v, "authPort", "23310",
                        "udp", "on", "accountingPort", "23311", "nasMode", "individual", "password", "ada")),
                new Write("PUT /virtual-servers/ridge", "/realms/new", Map.of("virtualServer", "ridge", "name",
                        "guests.example", "home0.address", "192.0.2.1:1812", "home0.transport", "udp", "home0.secret",
                        "guest-secret-1", "type", "failover", "confirmPassword", "ada")),
                new Write("DELETE /virtual-servers/ridge", s + "/delete", Map.of("version", v, "typed", "ridge",
                        "password", "ada")),
                new Write("POST /virtual-servers", "/vservers/new", Map.of("name", "ledge", "authPort", "23320",
                        "udp", "on", "accountingPort", "23321", "nasMode", "individual")),
                new Write("POST /virtual-servers/ridge/login-test", s + "/login-test", Map.of("user", "bob", "password",
                        "x")),
                new Write("POST /virtual-servers/ridge/store-check", s + "/auth/store-check?store=0", auth),
                new Write("POST /virtual-servers/ridge/ports", s + "/ports/23399/close", Map.of()),
                new Write("POST /virtual-servers/ridge/secret/rotate", s + "/rotate", Map.of("overlap", "24h",
                        "password", "ada")),
                new Write("POST /nas-clients", s + "/nas/new", Map.of("entry", "sw-ridge", "address", "10.9.0.1",
                        "tacacs", "off", "udp", "on")),
                new Write("POST /certificates", "/certs/new", Map.of("kind", "ca", "name", "new-ca", "pem",
                        CertsPageTest.PEM)),
                new Write("POST /certificates/_check", "/certs/check", Map.of("kind", "ca", "pem", CertsPageTest.PEM)),
                new Write("PUT /certificates/guest.harbour", "/certs/guest.harbour/renew", Map.of("version", "5", "pem",
                        CertsPageTest.PEM, "key", CertsPageTest.KEY, "confirmPassword", "ada")),
                new Write("DELETE /certificates/spare", "/certs/spare/delete", Map.of("version", "40", "password", "ada")),
                new Write("POST /proxy", "/realms/homes/uni/drain", Map.of()));
    }

    @Test
    void noWriteThatWasRefusedOrNotAnsweredIsCalledDone() {
        String ada = session("ada");
        Map<String, String> words = Map.of("", SILENT, "401 {}", "refused the token", "500 {\"error\":\"it broke\"}",
                "it broke", "503 {\"error\":\"no database\"}", "no database", "409 {\"error\":\"not now\"}", "not now");
        for (Write w : writes()) {
            words.forEach((answer, expected) -> {
                long before = done();
                FakeServerApi.BROKEN.put(w.request(), answer);
                String what = w.post() + " when " + w.request() + " answers " + answer;
                String said = said(ada, post(ada).formParams(w.fields()).when().post(w.post()), what);
                assertTrue(said.toLowerCase(Locale.ROOT).contains(expected.toLowerCase(Locale.ROOT)), what + ": " + said);
                assertEquals(before, done(), "nothing recorded as done: " + what);
                FakeServerApi.BROKEN.clear();
            });
        }
        assertTrue(FakeVirtualServers.ROWS.containsKey("ridge") && FakeCertificates.CERTS.containsKey("spare"));
    }

    /** The changes recorded: all but the passwords confirmed for them. */
    private long done() {
        return audit.recent(5000).stream().filter(e -> !e.sentence().startsWith("Confirmed the password")
                && !e.sentence().startsWith("Tested a login")).count();
    }

    @Test
    void everyOtherAnswerToAWriteIsPutInWords() {
        String ada = session("ada");
        for (Write w : writes()) {
            // the wording differs by page; what must not happen is an error page or a form that comes back silent
            Map.of("404 {}", "No such|older|refused it|answered 404", "405 {}", "answered 405|refused it",
                    "403 {}", "may not write|answered 403|refused it",
                    "412 {}", "Someone changed|was changed meanwhile|answered 412|refused it",
                    "422 nonsense", "refused it", "422 []", "refused it", "200 <html>", "not their management API")
                    .forEach((answer, expected) -> {
                        FakeServerApi.BROKEN.put(w.request(), answer);
                        String what = w.post() + " answered " + answer;
                        String said = said(ada, post(ada).formParams(w.fields()).when().post(w.post()), what);
                        assertTrue(Pattern.compile(expected).matcher(said).find(), what + ": " + said);
                        FakeServerApi.BROKEN.clear();
                    });
        }
    }

    @Test
    void aSettingNoFieldIsAboutIsNamed() {
        String ada = session("ada");
        String problem = "422 [{\"field\":\"odd.setting\",\"message\":\"is not possible here\"}]";
        for (Write w : writes()) {
            if (w.request().startsWith("PUT /virtual-servers") || w.post().endsWith("/nas/new")) {
                FakeServerApi.BROKEN.put(w.request(), problem);
                String said = said(ada, post(ada).formParams(w.fields()).when().post(w.post()), w.post());
                assertTrue(said.contains("odd.setting: is not possible here"), w.post() + ": " + said);
                FakeServerApi.BROKEN.clear();
            }
        }
    }

    @Test
    void tacacsSaysWhichPartIsMissing() {
        String vera = session("vera");
        String loaded = FakeServerApi.LOADED.get();
        FakeServerApi.LOADED.set("{\"servers\":[" + TacacsPageTest.server(1, true, false, TacacsPageTest.SHA, null) + "]}");
        FakeServerApi.BROKEN.put("GET /tacacs/rules", "500 {}");
        assertTrue(text(get(vera, "/tacacs")).contains("answered 500 for the rules"));
        FakeServerApi.BROKEN.put("GET /tacacs/rules", "404 {}");
        assertFalse(text(get(vera, "/tacacs")).contains("for the rules"), "no rules file is nothing to report");
        FakeServerApi.BROKEN.clear();
        FakeServerApi.BROKEN.put("GET /loaded", "404 {}");
        assertTrue(text(get(vera, "/tacacs")).contains("they need a newer release"));
        Map.of("", SILENT, "401 {}", "refused the token", "500 {}", "answered 500", "409 {\"error\":\"no rules here\"}",
                "no rules here", "422 nonsense", "refused it", "200 <html>", "not their management API")
                .forEach((answer, expected) -> {
                    FakeServerApi.BROKEN.clear();
                    FakeServerApi.BROKEN.put("POST /tacacs", answer);
                    String said = text(post(vera).formParam("user", "dave").formParam("device", "fw").when()
                            .post("/tacacs/check").then().statusCode(200).extract().asString());
                    assertTrue(said.contains(expected), answer + ": " + said);
                });
        FakeServerApi.LOADED.set(loaded);
    }
}
