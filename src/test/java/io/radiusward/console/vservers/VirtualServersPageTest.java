/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Virtual servers, read-only (VS1), against a stand-in for the RADIUS server's management API. */
@QuarkusTest
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
class VirtualServersPageTest {

    @Inject
    VirtualServers servers;


    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String session(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.100." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String session, String path) {
        return given().cookie(SessionTokens.COOKIE, session).when().get(path).then().statusCode(200).extract().asString();
    }

    @Test
    void everyRoleSeesTheListWithPortsNasClientsAndARateFromTheNextReading() {
        String vera = session("vera");
        String page = get(vera, "/vservers");
        assertTrue(page.contains("Virtual servers") && page.contains("href=\"/vservers\""), "in the navigation");
        assertTrue(page.contains("<a href=\"/vservers/default\">default</a>") && page.contains("<a href=\"/vservers/harbour\">harbour</a>"));
        assertTrue(page.contains(">21812 / 21813</span>") && page.contains("on 10.8.0.10") && page.contains("on all addresses"), page);
        assertTrue(page.contains("<td>2</td>"), "harbour's two NAS clients");
        assertTrue(page.contains("<th class=\"num\">Online</th><th>Logins, last hour</th>"),
                "how each is doing, not a request rate");
        assertTrue(page.contains("<input type=\"search\" name=\"q\""), "a search");
        assertTrue(get(vera, "/vservers?q=harbour").contains("<a href=\"/vservers/harbour\">harbour</a>")
                && !get(vera, "/vservers?q=harbour").contains("<a href=\"/vservers/default\">default</a>"),
                "searched by name");
        assertTrue(get(vera, "/vservers?q=21812").contains("21812 / 21813"), "and by port");
        assertTrue(page.contains("3 from unknown addresses"));
        assertTrue(page.contains("<th>Status</th>") && page.contains("read from the RADIUS server at"), "the review's wording");
        assertTrue(page.contains("hx-trigger=\"every 10s\""));
        FakeServerApi.HARBOUR_AUTH.addAndGet(1000);
        String again = get(vera, "/vservers/table");
        assertTrue(again.contains("<th class=\"num\">Online</th>"), "the same columns: " + again);
        assertTrue(given().cookie(SessionTokens.COOKIE, vera).queryParam("q", "harbour").when().get("/vservers").then()
                .extract().asString().contains("hx-get=\"/vservers/table?q=harbour\""), "the refresh keeps the search");
        assertTrue(!again.contains("<html"), "the table alone");
    }

    @Test
    void aVirtualServerHasItsFourReadOnlyTabs() {
        String otto = session("otto");
        String general = get(otto, "/vservers/harbour");
        assertTrue(general.contains("configuration file and are read-only here; NAS clients can still be added to it"),
                general);
        assertTrue(general.contains("UDP 21812</span> authentication") && general.contains("allow udp 81.2.69.160/29 → every RADIUS server : 21812,21813"), "hotel's range: " + general);
        assertTrue(general.contains("radclient auth --server &lt;radius server&gt;:21812"));
        assertTrue(!general.contains("Edit") && !general.contains("Delete"), "nothing to change yet");
        assertTrue(general.contains("radiusward radclient auth --server") && !general.contains("\nradclient "),
                "our own radclient, by its full name");
        assertTrue(general.contains("<dt>Authentication</dt>") && general.contains("href=\"/vservers/harbour/auth\">Authentication →</a>")
                && general.contains("<dt>Accounting</dt>") && general.contains("href=\"/vservers/harbour/acct\">Accounting →</a>"),
                "the other tabs summed up, with links");
        assertTrue(general.contains("silent for over an hour</a>") || general.contains("all heard from in the last hour"),
                "its NAS clients' health: " + general);
        assertTrue(general.contains("externalTrafficPolicy: Local"), "the chart keeps the devices' addresses");
        String nas = get(otto, "/vservers/harbour/nas");
        assertTrue(nas.contains(">hotel</a><div") && nas.contains("81.2.69.160/29"), "from /nas-clients: " + nas);
        assertTrue(get(otto, "/vservers/harbour/auth").contains("<b>default's</b>: it has none of its own"));
        String acct = get(otto, "/vservers/harbour/acct");
        assertTrue(acct.contains("virtual_server = harbour"), acct);
        assertTrue(acct.contains("href=\"/sessions?vs=harbour\">Active sessions →</a>")
                && acct.contains("href=\"/logins?vs=harbour\">Login log →</a>")
                && acct.contains("href=\"/accounting/tacacs?vs=harbour\">TACACS+ commands →</a>"), "its data, a click away");
        assertTrue(acct.indexOf("'s accounting</h2>") < acct.indexOf("How accounting works in this cluster</summary>"),
                "this server's facts first, the cluster's explanation folded after");
        assertTrue(acct.contains("<dt>Stop lost after</dt>") && acct.contains("service.idle.timeout</span> (2 h unless set)")
                && !acct.contains("by the idle timeout"), "the idle timeout with its length, in the Accounting page's words");
        assertTrue(acct.contains("set <span class=\"mono\">RADIUSWARD_ACCOUNTING_DB_URL</span>"),
                "without the database: where the counts would come from");
        assertTrue(acct.contains("<span class=\"mono\">maxLag</span> behind") && acct.contains("the cluster's, shared by"
                + " every virtual server"), "what holds up an answer, and that the sinks are the cluster's");
        assertTrue(!acct.contains("<dt>API token</dt>") && !acct.contains("<dt>Traces</dt>"), "not accounting");
        assertTrue(general.contains("<h2>Access</h2>") && general.contains("not the NAS clients' shared secret")
                && !general.contains("Rotate"), "the API token on General, apart from the shared secret");
        assertTrue(!acct.contains("Own sinks") && !acct.contains("badge ok\">writing"), "nothing the servers lack");
        String defaults = get(otto, "/vservers/default");
        assertTrue(defaults.contains("the cluster's own (<span class=\"mono\">config.api.token</span>)"), defaults);
        given().cookie(SessionTokens.COOKIE, otto).when().get("/vservers/harbour/nas").then()
                .body(containsString("aria-current=\"true\">NAS clients <span class=\"tab-count\">"));
    }

    @Test
    void anUnknownNameOrABadOneAndNoSessionAreHandled() {
        String ada = session("ada");
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/marina").then().statusCode(200)
                .body(containsString("No such virtual server"));
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/Not_A_Name").then().statusCode(404);
        given().redirects().follow(false).when().get("/vservers").then().statusCode(302);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers/harbour/edit").then().statusCode(404);
        given().cookie(SessionTokens.COOKIE, ada).when().get("/vservers").then()
                .body(containsString("New virtual server"));
        given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/vservers").then()
                .body(not(containsString("New virtual server")));
    }

    @Test
    void theAuthenticationTabShowsWhatItDecidesWith() {
        String otto = session("otto");
        String auth = get(otto, "/vservers/harbour/auth");
        assertTrue(auth.contains("<span class=\"mono\">users</span> · SQL database · PAP, CHAP, MS-CHAP"), auth);
        assertTrue(auth.contains("<dt>Methods</dt><dd>PAP, CHAP, MS-CHAP <span class=\"hint\" title=\"MAC authentication is PAP"),
                "its methods, and what MAC authentication is behind a ?");
        assertTrue(auth.contains("no answer, so the NAS asks its next RADIUS server — never a reject"),
                "what an unreachable store does");
        assertTrue(auth.contains("<dt>Message-Authenticator</dt>"), "Message-Authenticator from its NAS clients");
        String authz = get(otto, "/vservers/harbour/authz");
        assertTrue(authz.contains("A further device is refused, never disconnected for it") && !auth.contains("Simultaneous-Use"),
                "Simultaneous-Use on Authorization: " + authz);
        assertTrue(authz.contains("aria-current=\"true\">Authorization</a>") && authz.contains("<h2>What each group got</h2>")
                && !auth.contains("<h2>What they get</h2>"), "a tab of its own");
        assertTrue(auth.contains("TLS, PEAP (inside: MS-CHAPv2) <span class=\"note\">· TLS 1.2 and 1.3</span>"),
                "EAP with what PEAP offers inside, and the TLS versions");
        assertTrue(auth.contains("<span class=\"badge\">default&#39;s settings</span>")
                && auth.contains("so everything below is default's") && auth.contains("href=\"/vservers/default/auth\""),
                "default's settings said as such, with where to see them: " + auth);
        String defaults = get(otto, "/vservers/default/auth");
        assertTrue(defaults.contains("a change here changes them too") && defaults.contains("href=\"/vservers/harbour/auth\""),
                "default's own tab names who uses its settings");
        assertTrue(auth.contains("TLS, PEAP")
                && auth.contains("<a href=\"/certs?selected=%2Fetc%2Fradiusward%2Ftls%2Feap.pem\">radius.example.org</a>")
                && auth.contains("<a href=\"/certs?selected=%2Fetc%2Fradiusward%2Ftls%2Fusers-ca.pem\">Users CA</a>")
                , "EAP with its certificate and CA, each a link");
        assertTrue(auth.contains("asked after the password, 6 digits") && auth.contains("<dd>1 s "), auth);
        String defaultAuthz = get(otto, "/vservers/default/authz");
        assertTrue(defaultAuthz.contains("href=\"/realms?selected=pool:staff\">staff</a>")
                && defaultAuthz.contains("a rules file decides"), "pools and rules on Authorization: " + defaultAuthz);
        assertFalse(auth.contains("Compared with default"), "it uses default's: nothing to compare");

        FakeServerApi.HARBOUR_OWN_AUTH.set(true);
        try {
            String own = get(otto, "/vservers/harbour/auth");
            assertTrue(own.contains("its own: it decides with those only"), own);
            assertTrue(own.contains("<td>Methods</td>") && own.contains("<td>Proxy realms</td>"),
                    "methods and proxy realms compared too");
            assertTrue(own.contains("<a class=\"mono\" href=\"/realms?selected=pool:staff\">staff</a>")
                    && own.contains("href=\"/certs?selected=%2Fetc%2Fradiusward%2Ftls%2Fusers-ca.pem\">Users CA</a>"),
                    "default's pool and CA linked in the comparison: " + own);
            assertTrue(own.contains("Compared with default")
                    && own.contains("<tr class=\"vs-diff\"><td>Identity stores</td><td><div><span class=\"mono\">lobby</span>"
                            + " · users file <span class=\"mono\">/etc/radiusward/lobby-users</span>")
                    && own.contains("<tr class=\"vs-diff\"><td>Server certificate</td>")
                    && own.contains("<tr class=\"vs-diff\"><td>EAP</td><td>off</td><td>TLS, PEAP</td>")
                    && own.contains("<td>typed after the password, 8 digits</td><td>asked after the password, 6 digits</td>")
                    && own.contains("<td>250 ms</td><td>1 s</td>"), own);
            String ownAuthz = get(otto, "/vservers/harbour/authz");
            assertTrue(ownAuthz.contains("Europe/Kyiv") && ownAuthz.contains("daily</span>"),
                    "its time zone and counters on Authorization: " + ownAuthz);
            assertTrue(own.contains("lobby</span> · users file <span class=\"mono\">/etc/radiusward/lobby-users</span>"),
                    "where its users are: " + own);
        } finally {
            FakeServerApi.HARBOUR_OWN_AUTH.set(false);
        }
    }

    @Test
    void anOlderServerReportsOnlyTheStoresNames() {
        FakeServerApi.put("cove", java.util.Map.of("accounting.port", "21993"));
        String auth = get(session("otto"), "/vservers/cove/auth");
        assertTrue(auth.contains("<span class=\"mono\">users</span></div>")
                && auth.contains("report only the stores&#39; names") || auth.contains("report only the stores' names"),
                auth);
    }

    /** The review's header and summary line: state and main ports in one line, how it is doing on every tab. */
    @Test
    void everyTabLeadsWithItsStateAndMainPorts() {
        String otto = session("otto");
        for (String tab : List.of("", "/nas", "/auth", "/authz", "/acct")) {
            String page = get(otto, "/vservers/harbour" + tab);
            assertTrue(page.matches("(?s).*<h1>harbour <span class=\"badge (ok|bad)\">.*"), "its state by its name: " + tab);
            assertTrue(page.contains("<span class=\"mono\">UDP 21812 / 21813</span> on "), "its main ports: " + page);
            assertTrue(page.contains("<p class=\"status-strip vs-summary\">"), "the summary line on " + tab);
            assertTrue(page.contains(">Authorization</a>"), "five tabs");
        }
    }

    @Test
    void theHeaderCountsTheTransportsLeftToGeneral() {
        VirtualServers.VirtualServer v = servers.one("harbour").servers().getFirst();
        assertEquals("UDP 21812 / 21813", VirtualServersResource.mainPorts(v));
        assertEquals(v.otherPortCount(), VirtualServersResource.moreTransports(v), "the others beside UDP");
    }

    /** Authorization: one user's last reply asked right on the tab, apart from Test a login (which needs a password). */
    @Test
    void theAuthorizationTabLooksUpOneUser() {
        String otto = session("otto");
        String authz = get(otto, "/vservers/harbour/authz");
        assertTrue(authz.contains("<h2>What one user got</h2>") && authz.contains("<input type=\"search\" name=\"user\""),
                "a user name field on the tab: " + authz);
        assertTrue(authz.contains("The groups and their values live in the identity stores, which the console cannot list"),
                "an empty table says why");
        String none = given().cookie(SessionTokens.COOKIE, otto).queryParam("user", "nobody.here").when()
                .get("/vservers/harbour/authz").then().statusCode(200).extract().asString();
        assertTrue(none.contains("No accepted login of <span class=\"mono\">nobody.here</span> on harbour in the last 30 days"),
                "a user not seen says so: " + none);
    }

    /** General: what to set on the device folds when a server has many transports. */
    @Test
    void manyTransportsFoldWhatToSetOnTheDevice() {
        FakeServerApi.put("manyways", java.util.Map.of("accounting.port", "22301", "auth.port", "22300", "radsec.port",
                "22302", "dtls.port", "22303", "tcp.auth.port", "22304", "tcp.accounting.port", "22305"));
        String general = get(session("otto"), "/vservers/manyways");
        assertTrue(general.matches("(?s).*<details class=\"vs-device\"><summary>\\d+ transports: what to set on each</summary>.*"),
                "folded: " + general);
        FakeServerApi.put("fewways", java.util.Map.of("accounting.port", "22311", "auth.port", "22310"));
        assertFalse(get(session("otto"), "/vservers/fewways").contains("class=\"vs-device\""), "a few stay open");
    }

    /** A server on RadSec only says so in its header, not "TCP". */
    @Test
    void aRadsecOnlyServerSaysRadsec() {
        FakeServerApi.put("tlsonly", java.util.Map.of("radsec.port", "22520"));
        VirtualServers.VirtualServer v = servers.one("tlsonly").servers().getFirst();
        assertEquals("RadSec 22520", VirtualServersResource.mainPorts(v));
        assertTrue(get(session("otto"), "/vservers/tlsonly").contains("<span class=\"mono\">RadSec 22520</span>"));
    }

    /** The summary line names the certificate it counts the days of. */
    @Test
    void theSummaryLineNamesItsCertificate() {
        String page = get(session("otto"), "/vservers/default");
        assertTrue(page.matches("(?s).*· EAP certificate <a class=\"badge (ok|warn|bad)\" href=\"/certs\\?vs=default\""
                + " title=\"radius.example.org: the one of its certificates that expires first\">.*"), page);
    }

    /** The header says when it last changed and links its history; the tabs say how many and whose settings. */
    @Test
    void theHeaderAndTabsSayMoreAtAGlance() {
        String otto = session("otto");
        String page = get(otto, "/vservers/harbour");
        assertTrue(page.contains("<a href=\"/audit?vs=harbour\">History →</a>"), "its history a click away");
        assertTrue(page.matches("(?s).*>NAS clients <span class=\"tab-count\">\\d+</span>.*")
                && page.matches("(?s).*>Authentication <span class=\"tab-mark\">default(&#39;|')s</span>.*"),
                "counts and whose settings on the tabs: " + page);
        String list = get(otto, "/vservers");
        assertTrue(list.contains("<th class=\"col-changed\">Last changed</th>") && list.contains(">Has warnings ")
                && list.contains(">Own settings "), "the list's chips and column");
        String own = given().cookie(SessionTokens.COOKIE, otto).queryParam("show", "file").when().get("/vservers").then()
                .extract().asString();
        assertTrue(own.contains("<a class=\"chip on\" href=\"/vservers?\">From the file") || own.contains("chip on"),
                "a chosen chip, to take away: " + own);
        assertTrue(own.contains("hx-get=\"/vservers/table?show=file\""), "the refresh keeps it");
    }
}
