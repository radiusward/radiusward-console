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
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Accounting's pages over a real accounting database: a record opened, the live list, the cards, groups, retention. */
@QuarkusTest
@TestProfile(AccountingPagesDatabaseTest.WithAccounting.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class AccountingPagesDatabaseTest {

    static final String SCHEMA = "accounting_pages_it";
    static final String E1 = "00000000-0000-0000-0000-0000000000e1";

    public static class WithAccounting implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("CONSOLE_TEST_DB_URL");
            String user = System.getenv("CONSOLE_TEST_DB_USER");
            String password = System.getenv("CONSOLE_TEST_DB_PASSWORD");
            if (url == null || url.isBlank()) {
                return Map.of(); // read while tests are found, even when this test is switched off
            }
            int hall = TacacsLog.fnv1a("ap-hall-03");
            try (Connection c = DriverManager.getConnection(url, user, password);
                    Statement s = c.createStatement()) {
                s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA + "; SET search_path TO "
                        + SCHEMA + ";"
                        + " CREATE TABLE accounting_event (commit_day date NOT NULL, event_id uuid NOT NULL,"
                        + " log_position bigint NOT NULL, received_at timestamptz NOT NULL, source_event_at timestamptz,"
                        + " nas_id integer NOT NULL, server_id integer NOT NULL, session_key uuid, acct_session_id text,"
                        + " status_type smallint NOT NULL, session_seconds bigint, input_octets bigint NOT NULL,"
                        + " output_octets bigint NOT NULL, user_name text, framed_ip inet, nas_ip inet,"
                        + " calling_station_id text, terminate_cause integer, attributes jsonb, nas_device text,"
                        + " virtual_server text DEFAULT 'default', PRIMARY KEY (commit_day, event_id));"
                        + " INSERT INTO accounting_event VALUES (current_date, '" + E1 + "', 10, now() - interval '1 minute',"
                        + " now() - interval '61 seconds', " + hall + ", 2, '" + E1 + "', 'A1', 3, 5280, 359000000,"
                        + " 3600000000, 'c.dupont', '10.21.14.204', '10.0.4.17', '84-63-B0-E4-B2-BA', null,"
                        + " '{\"Cisco-AVPair\": [\"ip:vrf=guest\"]}', null, 'default');"
                        + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                        + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, started_at"
                        + " timestamptz, last_received_at timestamptz NOT NULL, stopped_at timestamptz, session_seconds"
                        + " bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, close_cause smallint"
                        + " NOT NULL DEFAULT 0, terminate_cause integer, nas_device text, virtual_server text DEFAULT"
                        + " 'default');"
                        + " INSERT INTO accounting_session VALUES ('" + E1 + "', " + hall + ", 'A1', 'c.dupont',"
                        + " '84-63-B0-E4-B2-BA',"
                        + " null, now() - interval '90 minutes', now() - interval '1 minute', null, 5280, 359000000,"
                        + " 3600000000, 0, null, null, 'default'),"
                        + " ('00000000-0000-0000-0000-0000000000e2', " + hall + ", 'B9', 'd.dupont', null, null,"
                        + " now() - interval '3 hours', now() - interval '1 hour', now() - interval '1 hour', 7200, 10, 20,"
                        + " 0, 1, null, 'default'),"
                        + " ('00000000-0000-0000-0000-0000000000e3', " + hall + ", 'C4', 'e.weber', null, null,"
                        + " now() - interval '4 hours', now() - interval '2 hours', now() - interval '2 hours', 7200,"
                        + " 500000000, 1600000000, 0, 2, null, 'default');"
                        + " CREATE TABLE auth_log (id bigserial, authdate timestamptz NOT NULL, username text,"
                        + " virtual_server text, reply text, store text, groups text, reply_summary text,"
                        + " protocol text NOT NULL DEFAULT 'radius', command text, reason text, nas text,"
                        + " calling_station_id text);"
                        + " INSERT INTO auth_log (authdate, username, virtual_server, reply, store, groups) VALUES"
                        + " (now() - interval '91 minutes', 'c.dupont', 'default', 'Access-Accept', 'users', 'staff');"
                        + " CREATE TABLE sink_settings (sink text PRIMARY KEY, mode text NOT NULL,"
                        + " events_retention_seconds bigint NOT NULL, sessions_retention_seconds bigint NOT NULL,"
                        + " tacacs_retention_seconds bigint NOT NULL, updated_at timestamptz NOT NULL DEFAULT now());"
                        + " INSERT INTO sink_settings VALUES ('pg', 'sessions+events', 7776000, 34560000, 2592000, now());"
                        + " CREATE TABLE tacacs_accounting (event_id uuid PRIMARY KEY, log_position bigint NOT NULL,"
                        + " committed_at timestamptz NOT NULL, device_id integer NOT NULL, server_id integer NOT NULL,"
                        + " record text NOT NULL, flags smallint NOT NULL, user_name text, port text, remote_address"
                        + " text, privilege_level smallint NOT NULL, authen_method smallint NOT NULL, authen_type"
                        + " smallint NOT NULL, authen_service smallint NOT NULL, task_id text, service text, cmd text,"
                        + " arguments text[] NOT NULL, virtual_server text DEFAULT 'default');"
                        + " INSERT INTO tacacs_accounting VALUES (gen_random_uuid(), 21, now() - interval '1 minute', 7,"
                        + " 1, 'stop', 0, 'm.novak', 'vty0', '10.8.0.14', 15, 6, 1, 1, '4470', 'shell', 'configure',"
                        + " '{service=shell,cmd=configure,cmd-arg=terminal,cmd-arg=<cr>}', 'default'),"
                        + " (gen_random_uuid(), 19, now() - interval '2 days', 7, 1, 'stop', 0, 'm.novak', 'vty0',"
                        + " '10.8.0.14', 15, 6, 1, 1, '4468', 'shell', 'show', '{service=shell,cmd=show,cmd-arg=version}',"
                        + " 'default')");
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

    private static String cookieOf(String name) {
        return TestForms.form().header("X-Forwarded-For", "198.51.107." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", name).formParam("password", name).redirects().follow(false).when()
                .post("/login").getCookie(SessionTokens.COOKIE);
    }

    /** A page with a link's query as the browser sends it: each parameter decoded once, not the string encoded again. */
    private static String getLink(String path, String query) {
        String cookie = TestForms.form().header("X-Forwarded-For", "198.51.107." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", "vera").formParam("password", "vera").redirects().follow(false).when()
                .post("/login").getCookie(SessionTokens.COOKIE);
        io.restassured.specification.RequestSpecification r = given().cookie(SessionTokens.COOKIE, cookie);
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=", 2);
            r = r.queryParam(java.net.URLDecoder.decode(kv[0], java.nio.charset.StandardCharsets.UTF_8),
                    java.net.URLDecoder.decode(kv.length > 1 ? kv[1] : "", java.nio.charset.StandardCharsets.UTF_8));
        }
        return r.when().get(path).then().statusCode(200).extract().asString();
    }

    private static String get(String path) {
        String cookie = TestForms.form().header("X-Forwarded-For", "198.51.107." + (NEXT.incrementAndGet() % 250 + 1))
                .formParam("name", "vera").formParam("password", "vera").redirects().follow(false).when()
                .post("/login").getCookie(SessionTokens.COOKIE);
        return given().cookie(SessionTokens.COOKIE, cookie).when().get(path).then().statusCode(200).extract().asString();
    }

    @Test
    void theRecordsPageHasTheMockupsCardsFollowsNewRecordsAndOpensOne() {
        String page = get("/accounting?window=today");
        assertTrue(page.contains("data-live=\"5\"") && page.contains("data-live-toggle>Pause</button>"), "live: " + page);
        assertTrue(!page.contains("History kept") && page.contains("records for 90 days, ended sessions 400 days"),
                "how long things are kept: a setting, said under the list, not a tile");
        assertTrue(page.contains("<span class=\"mono\">kafka</span> 12 KB of the log behind")
                && !page.contains("<span class=\"mono\">pg</span> caught up"), "under the rate: the sink behind, by name");
        String id = LocalDate.now(ZoneOffset.UTC) + "_" + E1;
        assertTrue(page.contains("selected=" + id), "each record opens");
        assertFalse(page.contains("<aside class=\"card\">"), "nothing open yet");

        String open = get("/accounting?selected=" + id);
        assertTrue(open.contains("<h2>Interim of <a href=\"/logins?q=c.dupont&amp;window=7d\" title=\"Their logins\">c.dupont</a></h2>") && open.contains("<dt>Sent by the NAS</dt>")
                && open.contains("1.0 s later") && open.contains(" · 10.0.4.17 · server 2</dd>"), open);
        assertTrue(open.contains(">Cisco-AVPair</td>") && open.contains("&quot;ip:vrf=guest&quot;")
                && open.contains("data-copy=\"acct-attrs\""), "its attributes, with Copy");
        assertFalse(open.contains("data-live=\""), "an open record stops the list following");

        String session = get("/accounting?session=" + E1);
        assertTrue(session.contains("Interim of <a href=\"/logins?q=c.dupont"), "one session's records open on its newest");
        assertTrue(get("/accounting?q=84:63:b0:e4:b2:ba").contains("selected=" + id), "a whole MAC, through its sessions");
        assertTrue(get("/accounting?q=c.dupont").contains("selected=" + id), "a user's exact name, through their sessions");
        String partly = get("/accounting?q=dupont");
        assertFalse(partly.contains("selected=" + id), "part of a name is not searched unless asked");
        assertTrue(partly.contains("Search part of a name or a session ID</a>") && partly.contains("part=true"), partly);
        assertTrue(get("/accounting?q=84:63:b0&part=true").contains("selected=" + id), "part of a MAC, when asked");
        assertTrue(get("/accounting?q=dupont&part=true").contains("selected=" + id), "part of a name, when asked");
        assertFalse(get("/accounting?q=84:63:b0").contains("data-live=\""), "a search does not follow");
    }

    /** The Accounting review: what it found, as it works now. */
    @Test
    void theReviewsPointsAsTheyWorkNow() {
        String records = get("/accounting?window=today");
        assertTrue(records.indexOf(">Ended sessions</a>") < records.indexOf(">Raw records</a>"),
                "sessions first, the raw records a tab (the second review)");
        assertTrue(records.contains("<th class=\"num\">Duration</th><th class=\"num\">Traffic</th>")
                && !records.contains("The committed record") && !records.contains("Sessions ended today"),
                "the names Active sessions uses; plain words; ended-today on its own tab");
        assertTrue(records.contains("<div class=\"list-bar\"><b>1 record</b> · today"), "the count above the list");
        assertTrue(records.contains("<div class=\"muted cert-sub mono\"><span class=\"u-nowrap\">84-63-B0-E4-B2-BA</span> ·"
                        + " <span class=\"u-nowrap\">10.21.14.204</span></div>"),
                "the MAC and address a search found, under the user, each whole, breaking between them");
        assertTrue(records.contains("data-live=\"5\""), "today follows new records too");
        assertTrue(get("/accounting?q=10.20.64.0/33").contains("10.20.64.0/33 is not an address range"));
        assertTrue(get("/accounting?q=10.21.14.0/24").contains("selected="), "a range finds the record's address");
        String ended = get("/accounting/sessions?q=d.dupont");
        assertTrue(ended.contains("<div class=\"status-strip\">") && ended.contains("Ended today <a href")
                && ended.contains(">Where</th>") && ended.contains("&amp;from=%2Faccounting%2Fsessions%3Fq%3Dd.dupont"),
                "its cards, and opening a session keeps the way back: " + ended);
        String opened = given().cookie(SessionTokens.COOKIE, cookieOf("vera")).queryParam("session", E1)
                .queryParam("from", "/accounting/sessions?q=dupont").when().get("/accounting?window=today").then().statusCode(200)
                .extract().asString();
        assertTrue(opened.contains("<a class=\"btn small\" href=\"/accounting/sessions?q=dupont\">← Ended sessions</a>"),
                opened);
        assertFalse(given().cookie(SessionTokens.COOKIE, cookieOf("vera")).queryParam("session", E1)
                .queryParam("from", "https://evil.example").when().get("/accounting?window=today").then().extract().asString()
                .contains("← Ended sessions"),
                "back leads to Ended sessions only");
        assertEquals("1.0 GB", Sessions.bytes(999_600_000L), "never 1000 MB");
        assertTrue(records.contains("data-suggest=\"/sessions/nas-names\""), "the NAS client typed");
        String tacacs = get("/accounting/tacacs?selected=21");
        assertTrue(tacacs.contains("<h2><span class=\"mono\">configure terminal</span></h2>")
                && tacacs.contains("Arguments, as the device sent them") && tacacs.contains(">cmd-arg</td>")
                && tacacs.contains("ASCII, login · method TACACS+") && tacacs.contains("selected=21\">"),
                "a TACACS+ record opens with every argument: " + tacacs);
    }

    @Test
    void endedSessionsUsageAndTacacsSayHowLongRecordsAreKeptAndUsageHasGroups() {
        assertTrue(get("/accounting/sessions").contains("kept 400 days · open one for its timeline, records and attributes"));
        String usage = get("/accounting/usage");
        assertTrue(usage.contains("<th>Group</th>") && usage.contains("<span class=\"mono\">staff</span>")
                && usage.contains("<option value=\"staff\">staff</option>"), usage);
        assertTrue(get("/accounting/usage?month=custom&from=2000-01-01&to=2000-01-31").contains("1 Jan 2000 – 31 Jan 2000"));
        String tacacs = get("/accounting/tacacs");
        assertTrue(tacacs.contains("kept 30 days") && !tacacs.contains("tacacs.retention")
                && tacacs.contains("<title>TACACS+ commands · Accounting"), "plain words, its own title");
    }

    /** The second Accounting review: sessions first, status in a line, abnormal endings and changes stand out. */
    @Test
    void theSecondReviewsLayout() {
        String ended = get("/accounting/sessions");
        assertTrue(ended.contains("<div class=\"status-strip\">") && ended.contains("Stop lost <a href=\"/accounting/sessions?how=idle\">"),
                "status in one line, each number a link: " + ended);
        assertFalse(ended.contains("class=\"card kpi\""), "no tiles");
        assertTrue(ended.contains("<span class=\"badge bad\">Lost-Carrier</span>"),
                "a lost carrier stands out, by its reason alone: no Stop · every row repeats");
        assertFalse(ended.contains("Stop · "), "never Stop · before the reason");
        assertTrue(ended.matches("(?s).*d\\.dupont.*<span class=\"badge\">[^<]*User-Request[^<]*</span>.*"),
                "a user's own end stays grey");
        assertTrue(ended.contains("class=\"chip\" href=\"/accounting/sessions?how=lost-carrier\">Lost carrier</a>"),
                "quick filters as chips");
        assertTrue(ended.indexOf("<div class=\"list-bar\">") < ended.indexOf("<table class=\"list-wraps\">"),
                "the count above the list");
        String lost = get("/accounting/sessions?how=lost-carrier");
        assertTrue(lost.contains("e.weber") && !lost.contains("d.dupont") && lost.contains("chip on"), "one click");
        assertTrue(get("/accounting/sessions?big=true").contains("e.weber")
                && !get("/accounting/sessions?big=true").contains("d.dupont"), "over 1 GB");

        String session = get("/accounting?session=" + E1);
        assertTrue(session.contains("<div class=\"timeline\">") && session.contains("<b>1 interim update</b>")
                && session.contains("<b>open</b> no Stop yet"), "a session as a timeline: " + session);

        String usage = get("/accounting/usage");
        assertTrue(usage.contains("<b>All 3 users</b>") && usage.contains("1–3 of <b>3</b> users")
                && usage.contains("<td class=\"num\"><b>3</b></td>"), "totals and how many: " + usage);
        assertTrue(usage.contains("sort=online\">Online</a>"), "sortable");
        String byName = get("/accounting/usage?sort=user");
        assertTrue(byName.indexOf(">c.dupont</a>") < byName.indexOf(">d.dupont</a>")
                && byName.indexOf(">d.dupont</a>") < byName.indexOf(">e.weber</a>") && byName.contains("User ↓"), byName);
        String byData = get("/accounting/usage");
        assertTrue(byData.indexOf(">c.dupont</a>") < byData.indexOf(">e.weber</a>"), "most data first by default");

        String tacacs = get("/accounting/tacacs?window=7d");
        assertTrue(tacacs.contains("<b>2</b> commands"), "a count: " + tacacs);
        assertTrue(tacacs.contains("<p class=\"status-strip\">") && tacacs.contains("Commands today <a href=\"/accounting/tacacs\"><b>1</b></a>"),
                "a status line, as the other tabs: " + tacacs);
        assertTrue(get("/accounting?window=today").contains("<title>Raw records · Accounting"), "its own title");
        assertTrue(tacacs.contains("<span class=\"badge warn\" title=\"changes the device\">change</span> <span class=\"mono\">configure terminal</span>")
                && !tacacs.contains("change</span> <span class=\"mono\">show version"), "changes marked");
        assertTrue(tacacs.matches("(?s).*selected=19\">\\d{1,2} [A-Z][a-z]{2} \\d{4} .*"), "an older one with its day");
        assertTrue(tacacs.matches("(?s).*selected=21\">\\d{2}:\\d{2}:\\d{2}</a>.*"), "today's: the time, as every tab");
        String changes = get("/accounting/tacacs?window=7d&changes=true");
        assertTrue(changes.contains("configure terminal") && !changes.contains("show version")
                && changes.contains("<b>1</b> commands"), "changes only");
    }

    /** The revalidation of the second review: its small points and details. */
    @Test
    void theRevalidationsPoints() {
        String combined = get("/accounting/sessions?how=lost-carrier&big=true");
        assertTrue(combined.contains("e.weber") && combined.contains("chip on\" href=\"/accounting/sessions?big=true\">Lost carrier")
                && combined.contains("chip on\" href=\"/accounting/sessions?how=lost-carrier\">Over 1 GB"),
                "chips combine, each turned off on its own: " + combined);
        assertFalse(get("/accounting/sessions?how=restart&big=true").contains("e.weber"), "both must hold");

        String past = get("/accounting/usage?page=4");
        assertTrue(past.contains("No more users: ") && past.contains(" has 3.")
                && past.contains("<a href=\"/accounting/usage\">Go to the last page</a>")
                && !past.contains("No sessions started"), past);
        assertTrue(past.contains("most data first<span"), "the order in words");
        String usage = get("/accounting/usage?sort=up");
        assertTrue(usage.contains("Up ↓") && usage.contains("sort=down\">Down</a>"), "Down and Up sort on their own");

        String tacacs = get("/accounting/tacacs?window=7d&changes=true");
        assertTrue(tacacs.contains("configure terminal") && !tacacs.contains("show version"), tacacs);
    }

    @Test
    void theTimelineSaysWhenThingsHappenedAtTheNas() {
        java.time.Instant stored = java.time.Instant.now();
        java.time.Instant start = stored.minusSeconds(4 * 3600 + 50 * 60);
        AccountingRecords.Record s1 = new AccountingRecords.Record(1, stored, AccountingRecords.START, "u", "n", null, "default",
                null, 0, 0, null, "k", java.time.LocalDate.now(), "e1", null, null, start);
        AccountingRecords.Record s2 = new AccountingRecords.Record(2, stored, AccountingRecords.STOP, "u", "n", null, "default",
                17400L, 0, 0, 2, "k", java.time.LocalDate.now(), "e2", null, null, stored.minusSeconds(60));
        java.util.List<String[]> line = AccountingResource.timeline(java.util.List.of(s2, s1));
        assertEquals("Start", line.get(0)[0]);
        assertEquals(Times.clockOrDay(start), line.get(0)[1], "the NAS's time, not when it was stored");
        assertTrue(line.get(1)[1].startsWith(Times.clockOrDay(stored.minusSeconds(60)))
                && line.get(1)[1].endsWith("Lost-Carrier") && line.get(1)[2].equals("bad"), String.join("|", line.get(1)));
        assertEquals("16,172 h 17 m", new UserUsage.Usage("u", "v", 1, 16172L * 3600 + 17 * 60, 0, 0).onlineText());
        assertTrue(TacacsCommands.changes("interface") && TacacsCommands.changes("switchport")
                && !TacacsCommands.changes("show") && !TacacsCommands.changes("PING") && !TacacsCommands.changes(""),
                "everything is a change but what only reads");
    }

    /** The shared layout (sessions review): what ended badly where and for whom, online now, an opened session. */
    @Test
    void endedSessionsSayWhatEndedBadlyAndLinkToTheOpenOnes() throws Exception {
        String ended = get("/accounting/sessions");
        assertTrue(ended.contains("<h3>How they ended badly</h3>") && ended.matches("(?s).*<div>Lost-Carrier <a href=[^>]*how=lost-carrier[^>]*>1</a></div>.*"),
                "how they ended badly, each a link: " + ended);
        assertTrue(ended.matches("(?s).*<h3>Who drops most</h3><div><span class=\"mono\">e\\.weber</span> <a href=\"/accounting/sessions\\?[^\"]*how=badly[^\"]*user=e\\.weber.*"),
                "who drops most: the same bad endings listed");
        assertTrue(ended.contains("<th>User</th><th class=\"col-place\">Where</th>") && ended.contains(">From – to</a></th>")
                && ended.contains(">Traffic</a></th><th>How it ended</th>"), "the shared columns, two of them sortable");
        assertTrue(get("/accounting/sessions?how=badly").contains("e.weber")
                && !get("/accounting/sessions?how=badly").contains(">d.dupont<"), "ended badly: not a user's own end");
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO accounting_session VALUES ('00000000-0000-0000-0000-0000000000e9', 1, 'Z9',"
                    + " 'c.dupont', null, null, now() - interval '5 hours', now() - interval '4 hours', now() - interval"
                    + " '4 hours', 3600, 10, 20, 0, 1, null, 'default')");
            try {
                assertTrue(get("/accounting/sessions?q=c.dupont").contains("href=\"/sessions?q=c.dupont\""
                        + " title=\"This user has a session open now\">online now →</a>"), "the open one linked");
            } finally {
                st.execute("DELETE FROM accounting_session WHERE session_key = '00000000-0000-0000-0000-0000000000e9'");
            }
        }
        String sorted = get("/accounting/sessions?sort=traffic");
        assertTrue(sorted.indexOf("e.weber") < sorted.indexOf("d.dupont") && sorted.contains("the most traffic first")
                && sorted.contains("Traffic ↓"), "sorted by traffic: the 2 GB session first");
        assertTrue(get("/accounting/sessions?ssid=staff").contains("No session"),
                "the SSID itself: a sink from before where sessions connected has none, not every name holding it");
        String opened = get("/accounting?session=00000000-0000-0000-0000-0000000000e2");
        assertTrue(opened.contains("<title>Session of d.dupont · Ended sessions"), "its own title");
        assertTrue(opened.contains("aria-current=\"true\">Ended sessions</a>") && opened.contains("class=\"card session-head\"")
                && opened.contains("d.dupont") && opened.contains(">User-Request</span>"),
                "an opened session keeps its tab and has its own header: " + opened);
    }

    /** The Ended sessions round: tabs on the title line, a strip of endings, a Stop lost session told as it is. */
    @Test
    void endedSessionsHaveAStripAndAStopLostSessionSaysWhatIsKnown() throws Exception {
        String ended = get("/accounting/sessions?window=7d");
        assertTrue(ended.contains("<div><h1>Accounting</h1><div class=\"seg head-tabs\">")
                && !ended.contains("u-overflow-visible\"><div class=\"filters u-bb-0\"><div class=\"seg\">"),
                "the tabs on the title line, not a card of their own");
        assertTrue(ended.contains("<section class=\"card status-card\">") && ended.contains("<svg class=\"strip-bars\"")
                && ended.matches("(?s).*data-label=\"[^\"]* · \\d+ ended badly · \\d+ ended normally\">.*"),
                "a strip of endings over time, each bar saying what it holds: " + ended);
        assertEquals("was 9 % yesterday", new AccountingRecords.Cards(0, null, 10, 8, 0, 2, null, 0, 100, 9).idleWasText());
        assertEquals("", new AccountingRecords.Cards(0, null, 10, 8, 0, 2, null, 0, 0, 0).idleWasText());
        String key = "00000000-0000-0000-0000-0000000000c3";
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            // a Stop lost: closed by the cluster at its last record, which is an Interim; no Stop ever came
            st.execute("INSERT INTO accounting_session VALUES ('" + key + "', 1, 'L1', 's.lost', null, null,"
                    + " now() - interval '4 hours', now() - interval '2 hours 30 minutes', now() - interval '2 hours 30 minutes',"
                    + " 5400, 10, 20, 3, null, null, 'default');"
                    + " INSERT INTO accounting_event VALUES (current_date, gen_random_uuid(), 900, now() - interval '4 hours',"
                    + " now() - interval '4 hours 3 seconds', 1, 1, '" + key + "', 'L1', 1, null, 0, 0, 's.lost', null, null, null,"
                    + " null, null, null, 'default'),"
                    + " (current_date, gen_random_uuid(), 901, now() - interval '2 hours 30 minutes', now() - interval"
                    + " '2 hours 30 minutes 1 second', 1, 1, '" + key + "', 'L1', 3, 5400, 10, 20, 's.lost', null, null, null,"
                    + " null, null, null, 'default')");
            try {
                String lost = get("/accounting?session=" + key);
                assertTrue(lost.contains("<b>closed</b> by the cluster · Stop lost") && !lost.contains("no Stop yet"),
                        "the timeline ends as the cluster closed it: " + lost);
                assertTrue(lost.contains("<dt>Last seen</dt>") && lost.contains("<dt>Closed</dt><dd>by the cluster"),
                        "the header says what is known: when it was last seen");
                java.util.regex.Matcher started = java.util.regex.Pattern.compile("<dt>Started</dt><dd>([^<]+)</dd>")
                        .matcher(lost);
                assertTrue(started.find() && lost.contains("<b>Start</b> " + started.group(1)),
                        "the header's start is the timeline's: the Start record's own time");
                java.util.regex.Matcher seen = java.util.regex.Pattern.compile("<dt>Last seen</dt><dd>([^ ]+) ·")
                        .matcher(lost);
                assertTrue(seen.find() && lost.contains("latest " + seen.group(1)),
                        "last seen is the timeline's latest: the last record's own time: " + lost);
                assertTrue(lost.contains("<a href=\"/logins?user=s.lost&amp;window=7d\" title=\"Their logins\">s.lost</a>"),
                        "the header's user a link to their logins");
                assertTrue(get("/accounting/sessions?how=idle&window=7d").matches("(?s).*s\\.lost.*– last seen .*"),
                        "the row: from – last seen");
            } finally {
                st.execute("DELETE FROM accounting_event WHERE session_key = '" + key + "';"
                        + " DELETE FROM accounting_session WHERE session_key = '" + key + "'");
            }
        }
        String open = get("/accounting?session=" + E1);
        assertTrue(open.contains("<title>Session of c.dupont · still open") && open.contains(">← Active sessions</a>")
                && open.contains("aria-current=\"true\">Raw records</a>"),
                "an open session's records: its own title, the way back, not under Ended sessions: " + open);
    }

    /** Newest first by the end each row shows (the NAS's start and session time), not by when it was stored. */
    @Test
    void endedSessionsAreInOrderOfTheirShownEnd() throws Exception {
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            // stored in one order (stopped_at), ended in the other (started_at + session_seconds)
            st.execute("INSERT INTO accounting_session VALUES"
                    + " ('00000000-0000-0000-0000-0000000000d1', 1, 'O1', 'o.later', null, null, now() - interval '2 hours',"
                    + " now() - interval '1 hour', now() - interval '50 minutes', 6600, 1, 1, 0, 1, null, 'default'),"
                    + " ('00000000-0000-0000-0000-0000000000d2', 1, 'O2', 'o.earlier', null, null, now() - interval '3 hours',"
                    + " now() - interval '2 hours', now() - interval '10 minutes', 600, 1, 1, 0, 1, null, 'default')");
            try {
                String ended = get("/accounting/sessions");
                assertTrue(ended.indexOf(">o.later</a>") < ended.indexOf(">o.earlier</a>"),
                        "the one that ended later first, though stored earlier: " + ended);
            } finally {
                st.execute("DELETE FROM accounting_session WHERE session_key IN ('00000000-0000-0000-0000-0000000000d1',"
                        + " '00000000-0000-0000-0000-0000000000d2')");
            }
        }
        List<String[]> bars = List.of(new String[] {"0", "0", "5", "0", "0", "12:00–13:00 · 0 ended badly · 3 ended normally", "", ""},
                new String[] {"10", "30", "0", "30", "0", "13:00–13:00 · 0 ended badly · 0 ended normally", "", ""});
        assertEquals("12:00–13:00 · 0 ended badly · 3 ended normally", AccountingResource.lastWithSessions(bars),
                "the label starts on the last slice that has sessions");
        String slice = given().cookie(SessionTokens.COOKIE, cookieOf("vera")).queryParam("window", "custom")
                .queryParam("from", "2026-12-01T00:00").queryParam("to", "2026-12-31T00:00").queryParam("was", "today")
                .when().get("/accounting/sessions").then().statusCode(200).extract().asString();
        assertTrue(slice.contains("Ended in the chosen time <b>") && slice.contains(">← today</a>")
                && !slice.contains("Ended today <a"), "a clicked bar: the chosen time counted, the way back: " + slice);
        assertTrue(slice.matches("(?s).*Stop lost <a href=\"/accounting/sessions\\?how=idle&amp;[^\"]*window=custom[^\"]*\"><b>\\d+</b></a>.*"),
                "its Stop lost counted for the chosen time too, its link that time's: " + slice);
    }

    @Inject
    VirtualServerAccounting vsAccounting;

    /** The list's health per virtual server: its open sessions and its last hour's logins, counted in one go. */
    @Test
    void eachVirtualServerHasItsOnlineAndLoginsCounted() throws Exception {
        java.util.Map<String, VirtualServerAccounting.Health> health = vsAccounting.health();
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement();
                java.sql.ResultSet r = st.executeQuery("SELECT coalesce(virtual_server, 'default'), count(*)"
                        + " FROM accounting_session WHERE stopped_at IS NULL GROUP BY 1")) {
            int seen = 0;
            while (r.next()) {
                assertEquals(r.getLong(2), health.get(r.getString(1)).online(), "online on " + r.getString(1));
                seen++;
            }
            assertTrue(seen > 0, "the test data has open sessions");
        }
        assertEquals("53 % rejected", new VirtualServerAccounting.Health(0, 17, 9).rejectedText());
        assertEquals("", new VirtualServerAccounting.Health(5, 0, 0).rejectedText(), "nothing without logins");
        assertTrue(new VirtualServerAccounting.Health(0, 17, 9).rejectsHigh());
        assertFalse(new VirtualServerAccounting.Health(0, 4, 4).rejectsHigh(), "too few logins to call it high");
        assertFalse(new VirtualServerAccounting.Health(0, 100, 20).rejectsHigh(), "a fifth is not high");
    }

    /** The Authorization tab: what each group's logins got, from the authentication log, one row per group and reply. */
    @Test
    void theAuthorizationTabShowsWhatEachGroupGot() throws Exception {
        VirtualServerAccounting.Given g = VirtualServerAccounting.given("staff", "VLAN 130 · Session-Timeout 28800 s"
                + " · Filter-Id staff-acl", true, 12, java.time.Instant.now());
        assertEquals("130", g.vlan());
        assertEquals("8 h", g.sessionText());
        assertEquals("staff-acl", g.filter());
        assertEquals("", g.speed(), "no speed sent");
        assertEquals("10 Mbit/s down, 2 Mbit/s up", VirtualServerAccounting.given("guests", "VLAN 40 · Session-Timeout"
                + " 7200 s · Speed 10 Mbit/s down, 2 Mbit/s up · IP 10.9.0.4", true, 3, java.time.Instant.now()).speed(),
                "the speed as the servers write it (WISPr, Huawei)");
        assertEquals("Rate-Limit 2M/10M", VirtualServerAccounting.given("", "Rate-Limit 2M/10M", false, 1,
                java.time.Instant.now()).speed(), "MikroTik's own words");
        assertEquals("1 h 30 m", VirtualServerAccounting.given("", "Session-Timeout 5400 s", false, 1,
                java.time.Instant.now()).sessionText());
        assertEquals("", VirtualServerAccounting.given(null, null, false, 1, java.time.Instant.now()).sessionText(),
                "nothing sent back: nothing to show");
        assertEquals("vs=lab&result=accepted&window=7d&ingroup=staff&gave=VLAN+130+%C2%B7+Session-Timeout+28800+s+%C2%B7"
                + "+Filter-Id+staff-acl", g.loginsQuery("lab"), "exactly its group and reply");
        assertEquals("vs=lab&result=accepted&window=7d&ingroup=-&gave=-&user=alice", VirtualServerAccounting.given(null,
                "IP 10.0.0.9", true, 1, java.time.Instant.now(), "alice").loginsQuery("lab"),
                "no group and nothing but an address: none of either, and the one user");
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO auth_log (authdate, username, reply, virtual_server, groups, reply_summary) VALUES"
                    + " (now() - interval '1 hour', 'g.one', 'Access-Accept', 'gtest', 'staff', 'VLAN 130 · Session-Timeout 28800 s · IP 10.1.0.5'),"
                    + " (now() - interval '2 hours', 'g.two', 'Access-Accept', 'gtest', 'staff', 'VLAN 130 · Session-Timeout 28800 s · IP 10.1.0.6'),"
                    + " (now() - interval '3 hours', 'g.two', 'Access-Accept', 'gtest', 'staff', 'VLAN 130 · Session-Timeout 28800 s · IP 10.1.0.7'),"
                    + " (now() - interval '1 hour', 'g.boss', 'Access-Accept', 'gtest', 'staff', 'VLAN 130 · Session-Timeout 43200 s'),"
                    + " (now() - interval '1 hour', 'g.bad', 'Access-Reject', 'gtest', 'staff', null),"
                    + " (now() - interval '9 days', 'g.old', 'Access-Accept', 'gtest', 'old-group', 'VLAN 9'),"
                    + " (now() - interval '1 hour', 'g.guest', 'Access-Accept', 'gtest', null, null),"
                    + " (now() - interval '1 hour', 'g.slow', 'Access-Accept', 'gtest', 'guests', 'VLAN 40 · Speed 10 Mbit/s down, 2 Mbit/s up · IP 10.9.0.4'),"
                    + " (now() - interval '2 hours', 'g.slow2', 'Access-Accept', 'gtest', 'guests', 'VLAN 40 · Speed 10 Mbit/s down, 2 Mbit/s up · IP 10.9.0.5')");
            try {
                List<VirtualServerAccounting.Given> given = vsAccounting.given("gtest");
                assertEquals(4, given.size(), "staff twice (one user's own timeout), guests, the user in no group: " + given);
                VirtualServerAccounting.Given guests = given.stream().filter(x -> x.groups().equals("guests")).findFirst()
                        .orElseThrow();
                assertEquals("10 Mbit/s down, 2 Mbit/s up", guests.speed());
                assertEquals(2, guests.users(), "the speed kept, each address left out: one row");
                String slow = getLink("/logins", guests.loginsQuery("gtest"));
                assertTrue(slow.contains(">g.slow<") && slow.contains(">g.slow2<") && !slow.contains(">g.one<"),
                        "its link finds those with that speed: " + slow);
                VirtualServerAccounting.Given staff = given.stream().filter(x -> x.groups().equals("staff")
                        && x.users() == 2).findFirst().orElseThrow();
                assertEquals("staff", staff.groups());
                assertEquals(2, staff.users(), "two users got the same, each address left out");
                assertTrue(staff.pooled() && staff.sessionText().equals("8 h"), "their addresses from a pool");
                assertTrue(given.stream().anyMatch(x -> x.groups().equals("staff") && x.sessionText().equals("12 h")),
                        "the exception on a row of its own");
                assertTrue(given.stream().anyMatch(x -> x.groups().isEmpty() && x.vlan().isEmpty()), "no group, nothing");
                assertTrue(given.stream().noneMatch(x -> x.groups().equals("old-group")), "only the last 7 days");
                VirtualServerAccounting.UserGiven two = vsAccounting.lastGiven("gtest", "g.two");
                assertEquals("staff", two.given().groups());
                assertEquals("10.1.0.6", two.address(), "their newest accepted login's address, not an older one");
                assertEquals("8 h", two.given().sessionText());
                assertEquals(null, vsAccounting.lastGiven("gtest", "g.bad"), "rejected only: nothing given");
                assertEquals("old-group", vsAccounting.lastGiven("gtest", "g.old").given().groups(),
                        "a user looks back 30 days, past the table's 7");
                assertEquals(null, vsAccounting.lastGiven("gtest", "g.never"), "never seen");
                String logins = getLink("/logins", staff.loginsQuery("gtest"));
                assertTrue(logins.contains(">g.one<") && logins.contains(">g.two<") && !logins.contains(">g.boss<")
                        && !logins.contains(">g.guest<") && !logins.contains(">g.bad<"),
                        "a row's link: the logins that got exactly that, not the same group's other reply: " + logins);
                assertTrue(logins.contains(">group staff ✕</a>") && logins.contains(">sent back VLAN 130 · Session-Timeout"
                        + " 8 h ✕</a>"), "both shown as filters, each to take away");
                VirtualServerAccounting.Given boss = given.stream().filter(x -> x.sessionText().equals("12 h")).findFirst()
                        .orElseThrow();
                assertTrue(boss.onePerson() && boss.user().equals("g.boss"), "one person's row named: " + boss);
                assertTrue(!staff.onePerson(), "two people: the group's row");
                String none = getLink("/logins", given.stream().filter(x -> x.groups().isEmpty()).findFirst()
                        .orElseThrow().loginsQuery("gtest"));
                assertTrue(none.contains(">g.guest<") && !none.contains(">g.one<") && !none.contains(">g.boss<"),
                        "in no group, sent back nothing: only those: " + none);
            } finally {
                st.execute("DELETE FROM auth_log WHERE virtual_server = 'gtest'");
            }
        }
    }
}
