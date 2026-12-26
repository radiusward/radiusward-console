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
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The Login log over a real authentication log: what its review asked for, page by page. */
@QuarkusTest
@TestProfile(LoginsPagesDatabaseTest.WithAuthLog.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class LoginsPagesDatabaseTest {

    static final String SCHEMA = "logins_pages_it";

    public static class WithAuthLog implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("CONSOLE_TEST_DB_URL");
            String user = System.getenv("CONSOLE_TEST_DB_USER");
            String password = System.getenv("CONSOLE_TEST_DB_PASSWORD");
            if (url == null || url.isBlank()) {
                return Map.of(); // read while tests are found, even when this test is switched off
            }
            try (Connection c = DriverManager.getConnection(url, user, password);
                    Statement s = c.createStatement()) {
                s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA + "; SET search_path TO "
                        + SCHEMA + ";"
                        + " CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT"
                        + " NULL, username text, calling_station_id text, reply text NOT NULL, reason text, virtual_server"
                        + " text NOT NULL DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius', command text,"
                        + " server_id integer, method text, nas_port_type text, store text, groups text, reply_summary"
                        + " text, one_time_code boolean, nas_port_id text, called_station_id text);"
                        + " INSERT INTO auth_log (id, authdate, nas, username, calling_station_id, reply, reason, protocol,"
                        + " command, server_id, method, nas_port_type, store, groups, reply_summary) VALUES"
                        + " (1, now() - interval '3 days', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                        + " 'wrong password', 'radius', null, 1, 'PEAP', 'Wireless-802.11', 'local', null, null),"
                        + " (2, now() - interval '2 days', 'core-sw', 'm.novak', '10.8.0.14', 'Access-Accept', null,"
                        + " 'tacacs', null, 1, 'ASCII', null, 'local', 'netops', 'VLAN 120 · Filter-Id staff'),"
                        + " (3, now() - interval '2 days', 'core-sw', 'm.novak', '10.8.0.14', 'Access-Accept', 'TACACS+"
                        + " authorization of show version: permitted', 'tacacs', 'show version', 1, null, null, null, null,"
                        + " null),"
                        + " (4, now() - interval '1 day', 'vpn-gw-2', 's.okafor', '198.51.100.7', 'Access-Reject',"
                        + " 'credentials or method rejected', 'radius', null, 1, 'PAP', 'Virtual', null, null, null);"
                        + " UPDATE auth_log SET called_station_id = 'A4-83-E7-00-11-20:Lobby' WHERE id = 1;"
                        + " CREATE TABLE auth_trace (id bigserial PRIMARY KEY, traced_at timestamptz NOT NULL, server_id"
                        + " integer NOT NULL, virtual_server text NOT NULL, condition_id text, username text,"
                        + " calling_station_id text, nas text, decision text NOT NULL, micros bigint NOT NULL, request"
                        + " text, steps jsonb NOT NULL, reply text, conversation text, round integer, protocol text NOT"
                        + " NULL DEFAULT 'radius');"
                        + " INSERT INTO auth_trace (traced_at, server_id, virtual_server, condition_id, username, nas,"
                        + " decision, micros, request, steps) VALUES (now() - interval '2 minutes', 2, 'default', 't1',"
                        + " 'j.meyer', 'ap-hall-03', 'Access-Reject', 1840, 'User-Name = j.meyer, User-Password = <16 bytes>',"
                        + " '[{\"stage\":\"request\",\"text\":\"request: User-Name = j.meyer\"},"
                        + "{\"stage\":\"group\",\"text\":\"group applies: staff\"},"
                        + "{\"stage\":\"decision\",\"text\":\"outside Login-Time Wk0800-1800\"}]'),"
                        // an EAP-TLS login of two rounds, kept together (ADR 0052, amended)
                        + " (now() - interval '5 minutes', 1, 'default', 't1', 'j.meyer', 'ap-hall-03', 'Access-Challenge',"
                        + " 900, null, '[{\"stage\":\"eap\",\"text\":\"EAP identity j.meyer: a new conversation,"
                        + " EAP-TLS offered first\"},{\"stage\":\"eap\",\"text\":\"EAP round 1 of EAP-TLS: 1 byte to"
                        + " the device, waiting for its answer\"}]'),"
                        + " (now() - interval '5 minutes' + interval '40 ms', 1, 'default', 't1', 'j.meyer', 'ap-hall-03',"
                        + " 'Access-Reject', 2300, null, '[{\"stage\":\"decision\",\"text\":\"TLS handshake failed:"
                        + " Received fatal alert: unknown_ca\"}]');"
                        + " UPDATE auth_trace SET conversation = 'eq7f2', round = 1 WHERE decision = 'Access-Challenge';"
                        + " UPDATE auth_trace SET conversation = 'eq7f2', round = 2 WHERE micros = 2300;"
                        // a TACACS+ command authorization (ADR 0052, amended)
                        + " INSERT INTO auth_trace (traced_at, server_id, virtual_server, username, nas, decision, micros,"
                        + " request, steps, protocol) VALUES (now() - interval '8 minutes', 1, 'default', 'j.meyer',"
                        + " 'core-sw-1', 'Access-Reject', 410, 'TACACS+ authorization of configure terminal',"
                        + " '[{\"stage\":\"rule\",\"text\":\"rule at line 7 of the TACACS+ rules matches j.meyer on"
                        + " core-sw-1\"},{\"stage\":\"decision\",\"text\":\"denied by show-only of line 7, pattern"
                        + " .*\"}]', 'tacacs')");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return Map.of(
                    "quarkus.datasource.accounting.active", "true",
                    "quarkus.datasource.accounting.jdbc.url", url + "?currentSchema=" + SCHEMA,
                    "quarkus.datasource.accounting.username", user,
                    "quarkus.datasource.accounting.password", password);
        }
    }

    private static final AtomicInteger NEXT = new AtomicInteger();

    private static String cookie(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.108." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when().post("/login")
                .getCookie(SessionTokens.COOKIE);
    }

    private static String get(String who, String path) {
        return given().cookie(SessionTokens.COOKIE, cookie(who)).when().get(path).then().statusCode(200).extract()
                .asString();
    }

    @Test
    void theListHasDatesACountAndTilesForTheChosenTime() {
        String page = get("vera", "/logins?window=7d");
        assertFalse(page.matches("(?s).*selected=1#login\">\\d\\d:\\d\\d:\\d\\d</a>.*"), "an older day's time has its date");
        assertTrue(page.contains("<div class=\"list-bar\">1–3 of <b>3</b><span class=\"muted\"> in the last 7 days, newest first"),
                "a count above the list: 3 logins, the command not among them: " + page);
        assertTrue(page.contains("Logins in 7 days <a href=\"/logins?window=7d\"><b>3</b></a> · Rejected")
                && page.contains("<span class=\"badge bad\">67 %</span>"), "the status line follows the time, a high share red");
        assertTrue(get("vera", "/logins?window=custom").contains("Pick a start and an end for “Custom…”"));
        assertTrue(page.matches("(?s).*selected=1#login\">\\d{1,2} \\w{3} \\d{4} \\d\\d:\\d\\d:\\d\\d</a>.*"),
                "an older day's entry keeps its seconds, to match a device's own log");
        assertTrue(page.contains("href=\"/logins?result=rejected&amp;window=7d\""), "its links keep the time: " + page);
        String commands = get("vera", "/logins?kind=commands&window=7d");
        assertTrue(commands.contains("Command checks in 7 days <a href=\"/logins?kind=commands&amp;window=7d\"><b>1</b>"),
                "it follows the kind: one command check, not three logins: " + commands);
        assertTrue(get("vera", "/logins?kind=virtual&window=7d").contains("1–1 of <b>1</b>"), "VPN and PPP");
    }

    @Test
    void thePanelKeepsTheTimeSaysWhatToDoAndFitsTacacs() {
        String reject = get("ada", "/logins?window=7d&selected=1");
        assertTrue(reject.matches("(?s).*<dt>When</dt><dd>\\d{1,2} \\w{3} \\d{4} \\d\\d:\\d\\d:\\d\\d</dd>.*"),
                "the full time, once, with seconds");
        assertTrue(reject.contains("href=\"/logins?q=3C-22-FB-91-0E-4A&amp;window=7d\""), "the device's logins, same time");
        assertTrue(reject.contains("Decided by</dt><dd>store <span class=\"mono\">local</span>")
                && !reject.contains("No store named"), "a store shown: no note saying there is none");
        assertTrue(reject.contains("&amp;back=%2Flogins%3Fwindow%3D7d%26selected%3D1\">Test this login"),
                "Test this login leads back here");
        String vague = get("ada", "/logins?window=7d&selected=4");
        assertTrue(vague.contains("rejected it without a more precise reason"), "a next step for the vague reason");

        String admin = get("ada", "/logins?window=7d&selected=2");
        assertTrue(admin.contains("Network admin · TACACS+ login") && !admin.contains("VLAN 120")
                && admin.contains("as the TACACS+ rules give them"), "no RADIUS reply for a device login: " + admin);
        String command = get("ada", "/logins?kind=commands&window=7d&selected=3");
        assertTrue(command.contains("TACACS+ authorization of a command") && command.contains(
                "<dt>Command</dt><dd class=\"mono\">show version</dd>"), "the command, accepted or not");
        assertTrue(command.contains("<div class=\"muted cert-sub mono\">show version</div>"), "in the list too");
    }

    @Test
    void theLogIsExportedAndTheLoginTestLeadsBack() {
        String csv = given().cookie(SessionTokens.COOKIE, cookie("vera")).when().get("/logins/export?window=7d").then()
                .statusCode(200).header("Content-Disposition", "attachment; filename=\"logins.csv\"").extract().asString();
        assertEquals(4, csv.split("\r\n").length, "a header and the three logins: " + csv);
        assertTrue(get("ada", "/logins?window=7d").contains("/login-test?back=%2Flogins%3Fwindow%3D7d\">Test a login</a>"),
                "Test a login in the head, for admins");
        assertFalse(get("vera", "/logins?window=7d").contains(">Test a login</a>"), "not for viewers");
        String test = given().cookie(SessionTokens.COOKIE, cookie("ada")).queryParam("user", "j.meyer")
                .queryParam("back", "/logins?window=7d").when().get("/vservers/harbour/login-test").then().statusCode(200)
                .extract().asString();
        assertTrue(test.contains("<a class=\"btn\" href=\"/logins?window=7d\">← Login log</a>")
                && test.contains("<input type=\"hidden\" name=\"back\" value=\"/logins?window=7d\">"), test);
        assertFalse(given().cookie(SessionTokens.COOKIE, cookie("ada")).queryParam("back", "https://evil.example")
                .when().get("/vservers/harbour/login-test").then().statusCode(200).extract().asString()
                .contains("← Login log"),
                "back leads to the Login log only");
    }

    /** Traces (ADR 0052, amended): the panel lists the user's and leads to the Traces page to read or start one. */
    @Test
    void theUsersTracesAreInItsPanelAndANewOneStartsOnTheTracesPage() {
        FakeServerApi.TRACES.clear();
        String page = get("ada", "/logins?window=7d&selected=1");
        assertTrue(page.contains("<h3 class=\"u-fs-14 u-mt-12\">Traces of j.meyer</h3>")
                && page.contains("<td class=\"u-cell\">1.8 ms</td>"), "the user's kept trace");
        assertTrue(page.contains("<td class=\"u-cell\">EAP-TLS · 2 rounds · 3.2 ms</td>"),
                "an EAP login's rounds as one: " + page);
        assertTrue(page.contains("<td class=\"u-cell\">TACACS+ · 410 µs</td>"), "a TACACS+ authorization traced");
        assertTrue(page.contains("href=\"/traces/new?kind=user&amp;name=j.meyer&amp;back=")
                && page.contains("href=\"/traces/new?kind=device&amp;name=3c:22:fb:91:0e:4a&amp;back="), page);
        assertFalse(get("vera", "/logins?window=7d&selected=1").contains("/traces/new"), "a viewer starts none");
        assertFalse(page.contains("running →"), "none runs: not said");
        FakeServerApi.TRACES.add("{\"id\":\"t1\",\"user\":\"alice\",\"until\":\"" + java.time.Instant.now().plusSeconds(900)
                + "\"}");
        try {
            assertTrue(get("vera", "/logins?window=7d").contains("<a href=\"/traces\">1 trace running →</a> alice"));
        } finally {
            FakeServerApi.TRACES.clear();
        }
        String location = given().cookie(SessionTokens.COOKIE, cookie("vera")).redirects().follow(false).when()
                .get("/logins/trace/1").then().statusCode(303).extract().header("Location");
        assertTrue(location.endsWith("/traces/1"), "an old link still leads there: " + location);
    }

    /** Traces: the list with where each login stopped, one opened, every step, and the start of each kind. */
    @Test
    void theTracesPageListsExplainsStartsAndStops() {
        FakeServerApi.TRACES.clear();
        String page = get("vera", "/traces");
        assertTrue(page.contains("<h1>Traces</h1>") && page.contains("3 shown, newest first"), page);
        assertTrue(page.contains("<div class=\"cert-sub\">TLS handshake failed: Received fatal alert: unknown_ca</div>")
                && page.contains("<div class=\"cert-sub\">outside Login-Time Wk0800-1800</div>"), "why, in the list");
        assertFalse(page.contains("href=\"/traces/new\""), "a viewer starts none");
        String tls = get("vera", "/traces?stop=tls");
        assertTrue(tls.contains("1 shown") && tls.contains("unknown_ca"), tls);
        assertTrue(get("vera", "/traces?q=nobody").contains("No traced login matches."));
        assertTrue(get("vera", "/traces?selected=999999").contains("<h1>Traces</h1>"), "one not kept any more: the list");

        int eap = Integer.parseInt(tls.replaceAll("(?s).*selected=(\\d+)#trace.*", "$1"));
        String open = get("vera", "/traces?stop=tls&selected=" + eap);
        assertTrue(open.contains("How far it got") && open.contains("<li class=\"bad\"><span class=\"mark\"")
                && open.contains("unknown_ca (round 2)") && open.contains("href=\"/traces/" + eap + "\""), open);
        String one = get("vera", "/traces/" + eap);
        assertTrue(one.contains("<h2>Round by round</h2>") && one.contains("EAP-TLS · 2 rounds")
                && one.indexOf("<summary>Round 1 ·") < one.indexOf("<summary>Round 2 ·")
                && one.contains("<details class=\"trace-round\" open><summary>Round 2 ·"), "the deciding round open: " + one);
        assertTrue(one.contains("data-copy=\"trace-text\"") && one.contains("Round 1 · "));
        int single = Integer.parseInt(get("vera", "/traces?stop=check").replaceAll("(?s).*selected=(\\d+)#trace.*", "$1"));
        String plain = get("vera", "/traces/" + single);
        assertTrue(plain.contains("<h2>Step by step</h2>") && !plain.contains("<details class=\"trace-round\"")
                && plain.contains(">Groups</span>"), plain);
        int command = Integer.parseInt(get("vera", "/traces?stop=rule").replaceAll("(?s).*selected=(\\d+)#trace.*", "$1"));
        assertTrue(get("vera", "/traces/" + command).contains("<span class=\"badge\">TACACS+</span>"));
        given().cookie(SessionTokens.COOKIE, cookie("vera")).when().get("/traces/999999").then().statusCode(404);

        // each kind started, by an operator, with who and why
        String form = get("otto", "/traces/new?kind=nas");
        assertTrue(form.contains("<option value=\"\">Choose…</option><option value=\""), "the NAS clients to choose from: " + form);
        String nas = form.replaceAll("(?s).*Choose…</option><option value=\"([^\"]+)\".*", "$1");
        String[][] kinds = {{"user", "j.meyer", "POST /trace?user=j.meyer&for=1h&by=ada&reason=ticket", "User <b class=\"mono\">j.meyer</b>"},
            {"device", "AABB.CCDD.EE01", "POST /trace?station=aa:bb:cc:dd:ee:01&for=1h&by=ada",
                "Device <b class=\"mono\">aa:bb:cc:dd:ee:01</b>"},
            {"nas", nas, "POST /trace?nas=" + nas + "&for=1h&by=ada", "NAS client <b class=\"mono\">" + nas + "</b>"}};
        for (String[] k : kinds) {
            String to = start("ada", k[0], k[1], "ada").statusCode(303).extract().header("Location");
            assertTrue(to.contains("/traces?done=started"), to);
            assertTrue(FakeServerApi.TRACE_CALLS.getLast().startsWith(k[2]), FakeServerApi.TRACE_CALLS.getLast());
            assertTrue(get("vera", "/traces").contains(k[3]), "running, for everyone to see");
        }
        String running = get("ada", "/traces");
        assertTrue(running.contains("href=\"/traces?trace=t1#caught\">2 logins</a>"), "t1 caught two logins: " + running);
        assertTrue(running.contains("ticket 4711") && running.contains("action=\"/traces/t1/stop\""));
        assertFalse(get("vera", "/traces").contains("/stop\""), "a viewer stops none");

        int calls = FakeServerApi.TRACE_CALLS.size();
        assertTrue(start("ada", "device", "printer-2f", "ada").statusCode(200).extract().asString()
                .contains("a MAC address: aa:bb:cc:dd:ee:ff"));
        assertTrue(start("ada", "nas", "no-such-nas", "ada").statusCode(200).extract().asString()
                .contains("one of the NAS clients"));
        assertTrue(start("ada", "user", " ", "ada").statusCode(200).extract().asString().contains("Whose logins to trace?"));
        assertTrue(start("ada", "user", "j.meyer", "not-her-password").statusCode(200).extract().asString()
                .contains("That password or code is not right."), "it records someone's logins: the password again");
        assertEquals(403, start("vera", "user", "x", "vera").extract().statusCode(), "viewers read traces, they start none");
        assertEquals(calls, FakeServerApi.TRACE_CALLS.size(), "nothing refused reached the servers");

        TestForms.form().cookie(SessionTokens.COOKIE, cookie("ada")).formParam("whom", "j.meyer").redirects().follow(false)
                .when().post("/traces/t1/stop").then().statusCode(303);
        assertEquals("DELETE /trace/t1", FakeServerApi.TRACE_CALLS.getLast(), "that one stopped");
        FakeServerApi.TRACES.clear();
    }

    private static io.restassured.response.ValidatableResponse start(String who, String kind, String name, String password) {
        return TestForms.form().cookie(SessionTokens.COOKIE, cookie(who)).formParam("kind", kind).formParam("name", name)
                .formParam("duration", "1h").formParam("reason", "ticket 4711").formParam("confirmPassword", password)
                .redirects().follow(false).when().post("/traces").then();
    }

    /** The Login log review: status in a line, one filter row, chips, why-where-who, repeats, the reason in red. */
    @Test
    void theReviewsLayout() throws Exception {
        String page = get("vera", "/logins?window=7d");
        assertFalse(page.contains("class=\"card kpi\""), "no tiles");
        assertTrue(page.contains("<div class=\"status-strip\">") && page.contains("as of ") && page.contains(">Refresh</a>"),
                "a status line, as of when, with Refresh");
        assertTrue(page.contains("<h3>Why they fail</h3>") && page.contains("<h3>Where they fail</h3>")
                && page.contains("<h3>Who fails most</h3>"), "the summary: " + page);
        assertTrue(page.matches("(?s).*<div>wrong password <a href=\"/logins\\?[^\"]*reason=wrong\\+password[^\"]*\">1</a></div>.*"),
                "a reason opens its rejects");
        assertTrue(page.matches("(?s).*<div>SSID Lobby <a href=\"/logins\\?[^\"]*ssid=Lobby[^\"]*\">1</a></div>.*"),
                "where: the SSID, and it opens its rejects by the SSID itself, not the word: " + page);
        String bySsid = get("vera", "/logins?window=7d&ssid=Lobby");
        assertTrue(bySsid.contains(">j.meyer</a>") && !bySsid.contains(">s.okafor</a>")
                && bySsid.contains("chip on\" href=\"/logins?window=7d\">SSID Lobby ✕</a>"), "the SSID's own, with ✕");
        assertTrue(page.contains("<th>Time</th><th>Who</th><th class=\"col-where\">Where</th><th>Result</th>")
                && page.contains("<span class=\"muted\">· SSID Lobby</span>"), "the table as the picture has it");
        assertTrue(page.contains("<span class=\"badge ok\">as of "), "as of when, first");
        assertTrue(page.contains("<span class=\"badge bad badge-reason\">wrong password</span>"), "the reason in red");
        assertTrue(page.contains("class=\"chip\" href=\"/logins?why=password&amp;window=7d\">Wrong password</a>")
                && page.contains(">Network admin</a>"), "quick chips, keeping the time");
        assertFalse(page.contains("name=\"kind\" aria-label") || page.contains("<select name=\"reason\""),
                "kind, result and reason are chips and summary lines, not three more boxes");

        assertTrue(get("vera", "/logins?window=7d&q=Lobby").contains(">j.meyer</a>"), "search by SSID");
        String password = get("vera", "/logins?window=7d&why=password");
        assertTrue(password.contains(">j.meyer</a>") && !password.contains(">s.okafor</a>")
                && password.contains("chip on"), "one click: the wrong passwords");
        String both = get("vera", "/logins?window=7d&why=password&kind=wifi");
        assertTrue(both.contains(">j.meyer</a>"), "chips combine");
        assertFalse(get("vera", "/logins?window=7d&why=password&kind=virtual").contains(">j.meyer</a>"));
        assertTrue(get("vera", "/logins?window=custom").contains("last hour (no dates chosen)"),
                "custom without dates says what it shows");

        assertTrue(page.contains("selected=1#login\">"), "opening a login jumps to it");
        assertFalse(page.contains(">Clear</a>"), "nothing to clear: only a time");
        assertTrue(get("vera", "/logins?window=7d&why=password").contains(">Clear</a>"));
        String open = get("vera", "/logins?window=7d&selected=1");
        assertTrue(open.contains("id=\"login\"") && open.contains("<span class=\"badge bad badge-reason\">wrong password</span><a"),
                "the panel: its anchor, and the reason in its badge");
        assertFalse(open.contains("Why, where and who"), "the summary gives way to an open login");
        assertTrue(open.contains("class=\"card login-panel\"") && open.contains("<dt>Kind</dt>"),
                "the kind is in the panel; the panel opens below the list on a narrow screen");

        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO auth_log (id, authdate, nas, username, reply, reason) VALUES"
                    + " (90, now() - interval '3 days' - interval '10 minutes', 'ap-hall-03', 'j.meyer', 'Access-Reject',"
                    + " 'wrong password'), (91, now() - interval '3 days' - interval '2 hours', 'ap-hall-03', 'j.meyer',"
                    + " 'Access-Reject', 'wrong password');"
                    // the same SSID through another access point, on a port: one line in "where"
                    + " INSERT INTO auth_log (id, authdate, nas, username, reply, reason, called_station_id, nas_port_id)"
                    + " VALUES (92, now() - interval '1 day', 'ap-hall-04', 'k.lee', 'Access-Reject', 'wrong password',"
                    + " 'A4-83-E7-00-11-21:Lobby', 'wlan0');"
                    // a denied command twice, and a login reject of the same user: the command counts its own
                    + " INSERT INTO auth_log (id, authdate, nas, username, reply, reason, protocol, command) VALUES"
                    + " (93, now() - interval '2 days' - interval '5 minutes', 'core-sw', 'm.novak', 'Access-Reject',"
                    + " 'TACACS+ authorization of configure terminal: denied', 'tacacs', 'configure terminal'),"
                    + " (94, now() - interval '2 days' - interval '4 minutes', 'core-sw', 'm.novak', 'Access-Reject',"
                    + " 'TACACS+ authorization of configure terminal: denied', 'tacacs', 'configure terminal'),"
                    + " (95, now() - interval '2 days' - interval '6 minutes', 'core-sw', 'm.novak', 'Access-Reject',"
                    + " 'wrong password', 'tacacs', null)");
            try {
                String repeated = get("vera", "/logins?window=7d&why=password");
                assertTrue(repeated.contains("× 2 in an hour"), "a repeat within the hour: " + repeated);
                assertFalse(repeated.contains("× 3 in an hour"), "not the one two hours before");
                String all = get("vera", "/logins?window=7d");
                assertEquals(1, all.split("<div>SSID Lobby ", -1).length - 1, "one line per SSID: " + all);
                assertTrue(all.matches("(?s).*<div>SSID Lobby <a href=[^>]*>2</a></div>.*"), "its rejects added");
                String commands = get("vera", "/logins?window=7d&kind=commands");
                assertTrue(commands.contains("× 2 in an hour") && !commands.contains("× 3 in an hour"),
                        "a command counts its own denials, not the user's other rejects: " + commands);
                assertTrue(commands.contains("<span class=\"badge bad badge-reason\">denied</span>")
                        && !commands.contains("badge-reason\">TACACS+ authorization of configure terminal"),
                        "the badge leaves out the command the row shows already");
            } finally {
                st.execute("DELETE FROM auth_log WHERE id BETWEEN 90 AND 95");
            }
        }
    }

    /** The second Login log round: exact links, a strip over time, Accepted, repeats grouped, a shorter panel. */
    @Test
    void theSecondRoundsLayout() throws Exception {
        String page = get("vera", "/logins?window=7d");
        assertTrue(page.matches("(?s).*<h3>Who fails most</h3><div><span class=\"mono\">[^<]+</span> <a href=\"/logins\\?[^\"]*user=.*"),
                "who: the user exactly, not every name holding the word");
        assertTrue(page.contains("<svg class=\"strip-bars\"") && page.contains("class=\"bar-bad\"")
                && page.matches("(?s).*<a href=\"/logins\\?[^\"]*window=custom[^\"]*from=[^\"]*\" data-label=\"[^\"]+\">.*"),
                "a strip over time, each bar a link to its slice: " + page);
        assertTrue(page.contains(">Accepted</a>") && page.contains(">Group repeats</a>"), "Accepted, and grouping");
        String accepted = get("vera", "/logins?window=7d&result=accepted");
        assertTrue(accepted.contains(">m.novak</a>") && !accepted.contains(">j.meyer</a>")
                && !accepted.contains("Why they fail"), "accepted only, without the reasons of rejects");
        String byUser = get("vera", "/logins?window=7d&user=j.meyer");
        assertTrue(byUser.contains(">j.meyer</a>") && !byUser.contains(">s.okafor</a>")
                && byUser.contains(">user j.meyer ✕</a>"), "one user exactly, with ✕");
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO auth_log (id, authdate, nas, username, calling_station_id, reply, reason) VALUES"
                    + " (96, now() - interval '3 days' + interval '1 minute', 'ap-hall-03', 'j.meyer',"
                    + " '3C-22-FB-91-0E-4A', 'Access-Reject', 'wrong password'),"
                    + " (97, now() - interval '3 days' + interval '2 minutes', 'ap-hall-03', 'j.meyer',"
                    + " '3C-22-FB-91-0E-4A', 'Access-Reject', 'wrong password')");
            try {
                String grouped = get("vera", "/logins?window=7d&group=true");
                assertTrue(grouped.contains("<thead><tr><th>Who</th>") && grouped.contains(">× 3</a>")
                        && grouped.split(">j.meyer</a>", -1).length == 2, "three attempts, one row: " + grouped);
                assertTrue(grouped.contains("user=j.meyer&amp;device=3C-22-FB-91-0E-4A&amp;reason=wrong+password"),
                        "the row opens each attempt");
            } finally {
                st.execute("DELETE FROM auth_log WHERE id IN (96, 97)");
            }
        }
        String open = get("ada", "/logins?window=7d&selected=2");
        String test = given().cookie(SessionTokens.COOKIE, cookie("ada")).queryParam("user", "j.meyer")
                .queryParam("nas", "ap-hall-03").queryParam("called", "A4-83-E7-00-11-20:Lobby")
                .queryParam("back", "/logins?window=7d").when().get("/vservers/default/login-test").then().statusCode(200)
                .extract().asString();
        assertTrue(test.contains("data-nav-section=\"/logins\"") && test.contains("value=\"A4-83-E7-00-11-20:Lobby\"")
                && test.contains(">Virtual server: default</a>") && test.contains("Access point and SSID")
                && test.contains("<div class=\"action-layout\">"),
                "Test a login: the Login log stays marked, the access point filled in, plain labels: " + test);
    }

    /** The strip's refinements: in the status card, marks, a label, the way back, the comparison in full. */
    @Test
    void theStripIsLabelledMarkedAndLeadsBack() {
        String page = get("vera", "/logins?window=7d");
        assertTrue(page.contains("<section class=\"card status-card\">") && page.indexOf("status-strip")
                < page.indexOf("strip-bars") && !page.contains("class=\"card strip\""), "the strip inside the status card");
        assertTrue(page.matches("(?s).*data-label=\"(today|yesterday|\\d{1,2} \\w{3}) \\d\\d:\\d\\d–\\d\\d:\\d\\d · \\d+ rejected · \\d+ accepted\">.*"),
                "each bar says what it holds: " + page);
        assertTrue(page.contains("data-strip-label>"), "and the line that shows it");
        assertTrue(page.matches("(?s).*<div class=\"strip-marks\">(<span>[^<]*</span>)*<span>(today|\\d{1,2} \\w{3})</span>.*"),
                "days marked under the bars");
        assertTrue(page.matches("(?s).*href=\"/logins\\?[^\"]*window=custom[^\"]*was=7d[^\"]*\" data-label.*"),
                "a bar remembers the window it came from");
        String slice = given().cookie(SessionTokens.COOKIE, cookie("vera")).queryParam("window", "custom")
                .queryParam("from", "2026-12-01T00:00").queryParam("to", "2026-12-02T00:00").queryParam("was", "7d")
                .when().get("/logins").then().statusCode(200).extract().asString();
        assertTrue(slice.contains(">← 7 days</a>"), "and leads back out: " + slice);
        assertEquals("was 25 % the 7 days before", new LoginLog.Counts(4, 2, 1, "", 0, 4).wasText("the 7 days before"));
        assertEquals("", new LoginLog.Counts(4, 2, 0, "", 0, 0).wasText("the 7 days before"), "nothing to compare");
        LoginLog.Strip strip = new LoginLog.Strip(List.of(), 1000);
        assertEquals(4, strip.height(2), "a few rejects are still seen");
        assertEquals(30, strip.height(1000));
        assertEquals(0, strip.height(0));
    }

    /** Groups counted and sorted by repeats; a group's repeats open exactly those attempts. */
    @Test
    void groupsAreCountedSortedAndOpenTheirAttempts() throws Exception {
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO auth_log (id, authdate, nas, username, calling_station_id, reply, reason) VALUES"
                    + " (80, now() - interval '1 day', 'ap-hall-03', 'r.peat', 'AA-BB-CC-00-00-01', 'Access-Reject',"
                    + " 'wrong password'), (81, now() - interval '1 day' + interval '1 minute', 'ap-hall-03', 'r.peat',"
                    + " 'AA-BB-CC-00-00-01', 'Access-Reject', 'wrong password'), (82, now() - interval '1 day'"
                    + " + interval '2 minutes', 'ap-hall-03', 'r.peat', 'AA-BB-CC-00-00-01', 'Access-Reject',"
                    + " 'wrong password'), (83, now() - interval '1 day' + interval '3 minutes', 'ap-hall-03', 'r.peat',"
                    + " 'AA-BB-CC-00-00-02', 'Access-Reject', 'wrong password'),"
                    // newer, but only once: first when the newest come first, not when the most repeats do
                    + " (84, now() - interval '1 minute', 'ap-hall-03', 'n.ewest', 'AA-BB-CC-00-00-03', 'Access-Reject',"
                    + " 'wrong password')");
            try {
                String grouped = get("vera", "/logins?window=7d&group=true&result=rejected");
                assertTrue(grouped.indexOf(">r.peat</a>") < grouped.indexOf(">n.ewest</a>"),
                        "the most repeats before the newest");
                assertTrue(grouped.matches("(?s).*1–\\d+ of <b>\\d+</b> groups<span class=\"muted\"> of \\d+ rejects .*most repeats first.*"),
                        "groups counted as groups: " + grouped);
                assertTrue(grouped.indexOf(">r.peat</a>") < grouped.indexOf(">j.meyer</a>")
                        && grouped.contains("title=\"These 3 attempts\">× 3</a>"), "the most repeats first");
                assertTrue(grouped.contains("Repeats ↓")
                        && grouped.matches("(?s).*<a href=\"/logins\\?[^\"]*gsort=last[^\"]*\">First – last</a>.*"), "sortable");
                assertTrue(grouped.contains("user=r.peat&amp;device=AA-BB-CC-00-00-01&amp;reason=wrong+password"
                        + "&amp;result=rejected\" title=\"These 3 attempts\">"), "× 3 opens these three");
                String three = given().cookie(SessionTokens.COOKIE, cookie("vera")).queryParam("window", "7d")
                        .queryParam("user", "r.peat").queryParam("device", "AA-BB-CC-00-00-01")
                        .queryParam("reason", "wrong password").queryParam("result", "rejected").when().get("/logins")
                        .then().statusCode(200).extract().asString();
                assertEquals(3, three.split(">r.peat</a>", -1).length - 1, "exactly those three: " + three);
                String newest = get("vera", "/logins?window=7d&group=true&result=rejected&gsort=last");
                assertTrue(newest.contains("the newest first") && newest.contains("First – last ↓")
                        && newest.indexOf(">n.ewest</a>") < newest.indexOf(">r.peat</a>"), "or the newest first");
            } finally {
                st.execute("DELETE FROM auth_log WHERE id BETWEEN 80 AND 84");
            }
        }
    }

    /** An accepted login says what became of its session: online now, or when and how it ended. */
    @Test
    void anAcceptedLoginLinksItsSession() throws Exception {
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, user_name text, calling_station_id"
                    + " text, started_at timestamptz, stopped_at timestamptz, close_cause smallint NOT NULL DEFAULT 0,"
                    + " terminate_cause integer);"
                    + " INSERT INTO auth_log (id, authdate, nas, username, calling_station_id, reply) VALUES"
                    + " (70, now() - interval '2 hours', 'ap-hall-03', 's.ession', 'AA-BB-CC-00-00-09', 'Access-Accept');"
                    + " INSERT INTO accounting_session VALUES ('00000000-0000-0000-0000-0000000000f1', 's.ession',"
                    + " 'aa:bb:cc:00:00:09', now() - interval '2 hours' + interval '20 seconds', now() - interval '1 hour',"
                    + " 1, 2)");
            try {
                String ended = get("vera", "/logins?window=7d&selected=70");
                assertTrue(ended.matches("(?s).*<dt>Session</dt><dd><a href=\"/accounting\\?session=00000000-0000-0000-0000-0000000000f1\">"
                        + "ended \\d\\d:\\d\\d:\\d\\d · Lost-Carrier →</a></dd>.*"),
                        "the session it started, ended, and how (its MAC written another way): " + ended);
                st.execute("UPDATE accounting_session SET stopped_at = NULL");
                assertTrue(get("vera", "/logins?window=7d&selected=70").contains("<dt>Session</dt><dd><a href=\"/sessions"
                        + "?selected=00000000-0000-0000-0000-0000000000f1#session\">online now →</a>"), "or online now");
                assertFalse(get("vera", "/logins?window=7d&selected=1").contains("<dt>Session</dt>"),
                        "a reject started no session");
            } finally {
                st.execute("DROP TABLE accounting_session; DELETE FROM auth_log WHERE id = 70");
            }
        }
    }

    /** The list by the login's own time, not by when it was stored: a server that writes late does not reorder it. */
    @Test
    void theListIsInTimeOrderHoweverLateALoginWasStored() throws Exception {
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            // stored last (the highest number), but the oldest of the three
            st.execute("INSERT INTO auth_log (id, authdate, nas, username, calling_station_id, reply) VALUES"
                    + " (60, now() - interval '10 minutes', 'ap-hall-03', 'l.newest', 'AA-00-00-00-00-01', 'Access-Accept'),"
                    + " (61, now() - interval '20 minutes', 'ap-hall-03', 'l.middle', 'AA-00-00-00-00-02', 'Access-Accept'),"
                    + " (69, now() - interval '50 minutes', 'ap-hall-03', 'l.late', 'AA-00-00-00-00-03', 'Access-Accept')");
            try {
                String hour = get("vera", "/logins");
                assertTrue(hour.indexOf(">l.newest</a>") < hour.indexOf(">l.middle</a>")
                        && hour.indexOf(">l.middle</a>") < hour.indexOf(">l.late</a>"), "newest first, by time: " + hour);
                String older = get("vera", "/logins?before=61");
                assertTrue(older.contains(">l.late</a>") && !older.contains(">l.newest</a>") && !older.contains(">l.middle</a>"),
                        "older ones: by time too, not by number");
            } finally {
                st.execute("DELETE FROM auth_log WHERE id IN (60, 61, 69)");
            }
        }
    }

    @Test
    void textsReadAsTheReviewAsked() {
        LoginLog.Login login = new LoginLog.Login(1, java.time.Instant.parse("2026-12-21T16:59:40Z"), "u", "d", "n",
                "default", "radius", true, null, 1, null, null, null, null, "VLAN 130 · Session-Timeout 28800 s", true,
                null, null, null);
        assertEquals("VLAN 130 · Session-Timeout 8 h", login.replySummaryText());
        LoginLog.Login five = new LoginLog.Login(1, java.time.Instant.parse("2026-12-21T16:59:40Z"), "u", "d", "n",
                "default", "radius", true, null, 1, null, null, null, null, "Session-Timeout 300 s · Idle 45 s", true,
                null, null, null);
        assertEquals("Session-Timeout 5 min · Idle 45 s", five.replySummaryText());
        LoginLog.Group g = new LoginLog.Group(login, 4, java.time.Instant.parse("2026-12-21T15:13:00Z"));
        assertTrue(g.rangeText().matches("21 Dec \\d\\d:13:00 – \\d\\d:59:40"), "the date once: " + g.rangeText());
        assertTrue(new LoginLog.Bar(java.time.Instant.now().minusSeconds(3600), java.time.Instant.now(), 1200, 5)
                .label().endsWith("5 rejected · 1,200 accepted"), "counts with separators");
        java.time.Instant now = java.time.Instant.now();
        LoginLog.Strip strip = new LoginLog.Strip(List.of(new LoginLog.Bar(now.minusSeconds(7200), now.minusSeconds(3600), 7, 2),
                new LoginLog.Bar(now.minusSeconds(3600), now, 0, 0)), 9);
        assertTrue(LoginsResource.lastWithLogins(strip).endsWith("2 rejected · 7 accepted"),
                "the newest slice with logins, not an empty one after it");
    }

    @Test
    void aBarLeadsBackAndAGroupsFiltersCanEachBeRemoved() {
        String page = get("vera", "/logins?window=7d");
        java.util.regex.Matcher bar = java.util.regex.Pattern.compile("<a href=\"/logins\\?([^\"]*was=7d[^\"]*)\" data-label")
                .matcher(page);
        assertTrue(bar.find(), "a bar link");
        String slice = given().cookie(SessionTokens.COOKIE, cookie("vera")).urlEncodingEnabled(false).when()
                .get("/logins?" + bar.group(1).replace("&amp;", "&")).then().statusCode(200).extract().asString();
        assertTrue(slice.contains(">← 7 days</a>"), "a clicked bar leads back out: " + slice);
        String attempts = given().cookie(SessionTokens.COOKIE, cookie("vera")).queryParam("window", "7d")
                .queryParam("user", "j.meyer").queryParam("device", "3C-22-FB-91-0E-4A").when().get("/logins").then()
                .statusCode(200).extract().asString();
        assertTrue(attempts.contains(">user j.meyer ✕</a>") && attempts.contains(">device 3C-22-FB-91-0E-4A ✕</a>"),
                "each filter of a group's attempts its own ✕: " + attempts);
        String withReason = given().cookie(SessionTokens.COOKIE, cookie("vera")).queryParam("window", "7d")
                .queryParam("user", "j.meyer").queryParam("reason", "wrong password").when().get("/logins").then()
                .statusCode(200).extract().asString();
        assertTrue(withReason.matches("(?s).*<a class=\"chip on\" href=\"/logins\\?[^\"]*\">reason wrong password ✕</a>.*")
                && withReason.indexOf(">reason wrong password ✕</a>") < withReason.indexOf(">Group repeats"),
                "the reason a chip like the others, beside them: " + withReason);
        assertFalse(page.matches("(?s).*data-strip-label>[^<]* · 0 rejected · 0 accepted<.*"),
                "the line under the strip starts on a slice with logins");
        String groupedOpen = get("vera", "/logins?window=7d&group=true&selected=1");
        assertTrue(groupedOpen.contains("<div class=\"muted cert-sub where-under\">"),
                "grouped, a login open: the place folds under the user");
    }
}
