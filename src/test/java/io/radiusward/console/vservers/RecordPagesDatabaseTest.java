/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.session.SessionTokens;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The pages that read what the servers wrote to PostgreSQL (sessions, ended sessions, records, usage, logins): each
 * filter against a count made with SQL, their CSV files, and what they say when a table is not there, is from an
 * older version, or holds nothing: never an error page.
 */
@QuarkusTest
@TestProfile(RecordPagesDatabaseTest.WithRecords.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class RecordPagesDatabaseTest {

    static final String SCHEMA = "record_pages_it";
    static final List<String> PAGES = List.of("/sessions", "/accounting/sessions", "/accounting?window=today",
            "/accounting/usage", "/accounting/tacacs", "/logins");
    static final List<String> EXPORTS = List.of("/sessions/export", "/accounting/sessions/export", "/accounting/export",
            "/accounting/usage/export", "/logins/export");

    public static class WithRecords implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("CONSOLE_TEST_DB_URL");
            if (url == null || url.isBlank()) {
                return Map.of(); // read while tests are found, even when this test is switched off
            }
            try {
                fill();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return Map.of(
                    "quarkus.datasource.accounting.active", "true",
                    "quarkus.datasource.accounting.jdbc.url", url + "?currentSchema=" + SCHEMA,
                    "quarkus.datasource.accounting.username", System.getenv("CONSOLE_TEST_DB_USER"),
                    "quarkus.datasource.accounting.password", System.getenv("CONSOLE_TEST_DB_PASSWORD"));
        }
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL"), System.getenv("CONSOLE_TEST_DB_USER"),
                System.getenv("CONSOLE_TEST_DB_PASSWORD"));
    }

    private static void sql(String statements) throws Exception {
        try (Connection c = connect();
                Statement s = c.createStatement()) {
            s.execute("SET search_path TO " + SCHEMA + "; " + statements);
        }
    }

    private static long count(String from) throws Exception {
        try (Connection c = connect();
                Statement s = c.createStatement()) {
            s.execute("SET search_path TO " + SCHEMA);
            try (ResultSet r = s.executeQuery("SELECT count(*) FROM " + from)) {
                r.next();
                return r.getLong(1);
            }
        }
    }

    private static void fill() throws Exception {
        String data = new String(RecordPagesDatabaseTest.class.getResourceAsStream("/layout-data.sql").readAllBytes(),
                StandardCharsets.UTF_8).replace("{nas}", Integer.toString(TacacsLog.fnv1a("ap-hall-03")));
        try (Connection c = connect();
                Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA + "; SET search_path TO "
                    + SCHEMA + "; " + data);
        }
    }

    private static boolean changed;

    @AfterEach
    void asItWas() throws Exception {
        if (changed) {
            fill();
            changed = false;
        }
    }

    private static void change(String statements) throws Exception {
        changed = true;
        sql(statements);
    }

    /** The rows of the CSV file at {@code path}. */
    private static List<String> csv(String path) {
        String body = given().cookie(SessionTokens.COOKIE, session("ada")).when().get(path).then().statusCode(200)
                .header("Cache-Control", "no-store").contentType("text/csv").extract().asString();
        List<String> lines = body.lines().toList();
        return lines.subList(1, lines.size());
    }

    @Test
    void activeSessionsAreFilteredAsTheTableHoldsThem() throws Exception {
        String open = "accounting_session WHERE stopped_at IS NULL";
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("", "");
        filters.put("vs=harbour-guests", " AND virtual_server = 'harbour-guests'");
        filters.put("ssid=eduroam", " AND called_station_id LIKE '%:eduroam'");
        filters.put("via=wifi", " AND nas_port_type = 19");
        filters.put("via=wired", " AND nas_port_type = 15");
        filters.put("via=virtual", " AND nas_port_type = 5");
        filters.put("quiet=true", " AND last_received_at < now() - interval '10 minutes'");
        filters.put("big=true", " AND input_octets + output_octets > 1000000000");
        filters.put("started=today", " AND started_at >= current_date");
        filters.put("started=hour", " AND started_at >= now() - interval '1 hour'");
        filters.put("q=10.7.0.0/16", " AND framed_ip <<= '10.7.0.0/16'");
        filters.put("nas=ap-hall-03", "");
        filters.put("nas=no-such-nas", " AND false");
        filters.put("via=wifi&vs=default&quiet=true", " AND nas_port_type = 19 AND virtual_server = 'default'"
                + " AND last_received_at < now() - interval '10 minutes'");
        for (Map.Entry<String, String> f : filters.entrySet()) {
            assertEquals(count(open + f.getValue()), csv("/sessions/export?page=0&" + f.getKey()).size(), f.getKey());
            get(session("ada"), "/sessions?page=0&" + f.getKey());
        }
    }

    @Test
    void endedSessionsAreFilteredAsTheTableHoldsThem() throws Exception {
        String ended = "accounting_session WHERE stopped_at IS NOT NULL";
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("", "");
        filters.put("how=operator", " AND close_cause = 4");
        filters.put("how=restart", " AND close_cause = 2");
        filters.put("how=idle", " AND close_cause = 3");
        filters.put("how=lost-carrier", " AND terminate_cause = 2");
        filters.put("how=admin", " AND (terminate_cause IN (6, 7) OR close_cause = 4)");
        filters.put("how=stop", " AND close_cause NOT IN (2, 3, 4)");
        filters.put("user=firstname.lastname507", " AND user_name = 'firstname.lastname507'");
        filters.put("how=badly", " AND " + TerminateCauses.BADLY);
        filters.put("nas=ap-hall-03", "");
        filters.put("nas=no-such-nas", " AND false");
        filters.put("q=10.30.7.0/24", " AND framed_ip <<= '10.30.7.0/24'");
        filters.put("q=A0-B1-C2-10", " AND calling_station_id LIKE 'A0-B1-C2-10%'");
        filters.put("q=Building-North", " AND called_station_id LIKE '%Building-North'");
        filters.put("big=true", " AND input_octets + output_octets > 1000000000");
        for (Map.Entry<String, String> f : filters.entrySet()) {
            assertEquals(count(ended + f.getValue()), f.getKey().startsWith("user=")
                    ? users(get(session("ada"), "/accounting/sessions?window=7d&" + f.getKey())).size()
                    : csv("/accounting/sessions/export?window=7d&" + f.getKey()).size(), f.getKey());
        }
        String all = get(session("ada"), "/accounting/sessions?window=7d");
        for (String how : new String[] {"NAS restart", "Stop lost", "Closed by an operator", "Lost-Carrier"}) {
            assertTrue(all.contains(how), how);
        }
    }

    private static List<String> users(String page) {
        Matcher m = Pattern.compile("firstname\\.lastname\\d+").matcher(page.substring(page.indexOf("<tbody>")));
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        while (m.find()) {
            out.add(m.group());
        }
        return List.copyOf(out);
    }

    @Test
    void eachOrderPutsItsFirstOnTop() {
        String ada = session("ada");
        assertEquals("firstname.lastname120", users(get(ada, "/sessions?sort=longest")).getFirst());
        assertEquals("firstname.lastname1", users(get(ada, "/sessions")).getFirst());
        assertEquals("firstname.lastname620", users(get(ada, "/accounting/sessions?window=7d&sort=longest")).getFirst());
        String first = users(get(ada, "/accounting/sessions?window=7d&sort=traffic")).getFirst();
        assertTrue((Integer.parseInt(first.substring("firstname.lastname".length())) - 500) % 15 == 0, first);
        List<String> page2 = users(get(ada, "/accounting/sessions?window=7d&page=1"));
        assertTrue(java.util.Collections.disjoint(users(get(ada, "/accounting/sessions?window=7d&page=0")), page2));
    }

    @Test
    void recordsAndLoginsAreFilteredAsTheirTablesHoldThem() throws Exception {
        for (Map.Entry<String, Integer> type : Map.of("start", 1, "stop", 2, "interim", 3, "on-off", 7).entrySet()) {
            assertEquals(count("accounting_event WHERE status_type = " + type.getValue()),
                    csv("/accounting/export?window=7d&type=" + type.getKey()).size(), type.getKey());
        }
        String logins = "auth_log WHERE (protocol = 'radius' OR command IS NULL) AND authdate > now() - interval '7 days'";
        Map<String, String> filters = new java.util.LinkedHashMap<>();
        filters.put("", "");
        filters.put("nas=core-switch-building-north-1", " AND nas = 'core-switch-building-north-1'");
        filters.put("kind=tacacs", " AND protocol = 'tacacs'");
        filters.put("kind=wifi", " AND nas_port_type LIKE 'Wireless%'");
        filters.put("kind=wired", " AND nas_port_type = 'Ethernet'");
        filters.put("result=rejected", " AND reply = 'Access-Reject'");
        filters.put("result=accepted", " AND reply = 'Access-Accept'");
        filters.put("why=unknown", " AND reason LIKE 'user not in any store%'");
        filters.put("why=password", " AND reason LIKE 'wrong password%'");
        filters.put("ssid=Conference-5G-Building-North", " AND called_station_id LIKE '%:Conference-5G-Building-North'");
        filters.put("user=firstname.lastname7", " AND username = 'firstname.lastname7'");
        for (Map.Entry<String, String> f : filters.entrySet()) {
            assertEquals(count(logins + f.getValue()), csv("/logins/export?window=7d&" + f.getKey()).size(), f.getKey());
            get(session("ada"), "/logins?window=7d&" + f.getKey());
        }
    }

    @Test
    void whenATableIsNotThereThePageSaysSo() throws Exception {
        change("DROP TABLE accounting_session, accounting_event, auth_log, auth_trace, sink_settings");
        assertAll(PAGES.stream().map(p -> () -> {
            String page = get(session("ada"), p);
            assertTrue(page.contains("No sessions yet") || page.contains("No accounting yet") || page.contains("No logins yet")
                    || page.contains("No TACACS+") || page.contains("creates"), p + ": " + page);
        }));
        assertAll(EXPORTS.stream().map(p -> () -> assertExportSays(p)));
        assertExportSays("/accounting/tacacs/export");
    }

    @Test
    void whenATableIsFromAnOlderVersionThePageSaysSoOrGoesWithout() throws Exception {
        change("ALTER TABLE accounting_session DROP COLUMN user_name; ALTER TABLE accounting_event DROP COLUMN user_name;"
                + " ALTER TABLE auth_log DROP COLUMN username");
        assertAll(PAGES.stream().map(p -> () -> get(session("ada"), p)));
        assertAll(EXPORTS.stream().map(p -> () -> assertExportSays(p)));
    }

    /** A file is never empty because its table could not be read: that would look like nothing happened. */
    private static void assertExportSays(String path) {
        var r = given().cookie(SessionTokens.COOKIE, session("ada")).when().get(path);
        assertEquals(503, r.statusCode(), path + ": " + r.asString());
        assertFalse(r.asString().isBlank(), path);
        assertFalse(r.asString().contains("ERROR:"), "in words, not PostgreSQL's: " + r.asString());
    }

    @Test
    void anOlderTableWithoutTheNewerColumnsIsStillRead() throws Exception {
        change("ALTER TABLE accounting_session DROP COLUMN called_station_id, DROP COLUMN nas_port_id,"
                + " DROP COLUMN nas_port_type, DROP COLUMN framed_ipv6_prefix, DROP COLUMN delegated_ipv6_prefix;"
                + " ALTER TABLE auth_log DROP COLUMN server_id, DROP COLUMN method, DROP COLUMN nas_port_type,"
                + " DROP COLUMN store, DROP COLUMN groups, DROP COLUMN reply_summary, DROP COLUMN one_time_code,"
                + " DROP COLUMN nas_port_id, DROP COLUMN called_station_id");
        assertEquals(120, csv("/sessions/export").size());
        assertEquals(120, csv("/accounting/sessions/export?window=7d").size());
        assertEquals(count("auth_log WHERE command IS NULL OR protocol = 'radius'"), csv("/logins/export?window=7d").size());
        // what the table does not say matches nothing, rather than everything
        assertEquals(0, csv("/sessions/export?ssid=eduroam").size());
        assertEquals(0, csv("/logins/export?window=7d&ssid=eduroam").size());
        assertEquals(0, csv("/logins/export?window=7d&kind=wired").size());
        for (String p : List.of("/sessions?selected=" + key("open7"), "/accounting/sessions?window=7d&ssid=eduroam",
                "/logins?window=today", "/logins?window=7d&group=true", "/logins?selected=1")) {
            get(session("ada"), p);
        }
    }

    @Test
    void emptyTablesAreSaidInWords() throws Exception {
        change("TRUNCATE accounting_session, accounting_event, auth_log, auth_trace, sink_settings");
        assertAll(PAGES.stream().map(p -> () -> {
            // without the random CSRF token, which may hold these letters
            String page = get(session("ada"), p).replaceAll("name=\"csrf-token\" content=\"[^\"]*\"", "");
            assertFalse(page.contains("NaN") || page.contains("null"), p + ": " + page);
        }));
        for (String p : EXPORTS) {
            assertEquals(0, csv(p).size(), p);
        }
    }

    @Test
    void sessionsWithNothingButTheirKeyAreShown() throws Exception {
        change("TRUNCATE accounting_session, accounting_event, auth_log;"
                + " INSERT INTO accounting_session (session_key, nas_id, input_octets, output_octets, last_received_at,"
                + " virtual_server) VALUES ('00000000-0000-0000-0000-0000000000a1', 99, 0, 0, now(), NULL);"
                + " INSERT INTO accounting_session (session_key, nas_id, input_octets, output_octets, last_received_at,"
                + " stopped_at, virtual_server) VALUES ('00000000-0000-0000-0000-0000000000a2', 99, 0, 0, now(), now(), NULL);"
                + " INSERT INTO accounting_event (commit_day, event_id, log_position, received_at, nas_id, server_id,"
                + " status_type, input_octets, output_octets, virtual_server) VALUES (current_date,"
                + " '00000000-0000-0000-0000-0000000000a3', 1, now(), 99, 1, 15, 0, 0, NULL);"
                + " INSERT INTO auth_log (id, authdate, nas, reply) VALUES (9001, now(), 'nas-x', 'Access-Reject')");
        String ada = session("ada");
        for (String p : List.of("/sessions", "/sessions?selected=00000000-0000-0000-0000-0000000000a1", "/accounting/sessions",
                "/accounting?window=today", "/accounting?session=00000000-0000-0000-0000-0000000000a2",
                "/accounting/usage", "/logins", "/logins?selected=9001", "/logins?group=true")) {
            String page = get(ada, p);
            assertFalse(page.matches("(?s).*[>\\s]null[<\\s].*"), p + ": " + page);
        }
        assertEquals(1, csv("/sessions/export").size());
        assertFalse(csv("/sessions/export").getFirst().contains("null"), csv("/sessions/export").getFirst());
        assertFalse(csv("/accounting/sessions/export").getFirst().contains("null"), csv("/accounting/sessions/export").getFirst());
        assertFalse(csv("/accounting/export").getFirst().contains("null"), csv("/accounting/export").getFirst());
        assertFalse(csv("/logins/export").getFirst().contains("null"), csv("/logins/export").getFirst());
    }

    private static String answered(String action, String... form) {
        var f = io.radiusward.console.TestForms.post(session("ada")).formParam("confirmPassword", "ada");
        for (int i = 0; i < form.length; i += 2) {
            f = f.formParam(form[i], form[i + 1]);
        }
        return java.net.URLDecoder.decode(f.when().post("/sessions/" + action).then().statusCode(303).extract()
                .header("Location"), StandardCharsets.UTF_8);
    }

    private static String key(String of) throws Exception {
        try (Connection c = connect();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT md5('" + of + "')::uuid")) {
            r.next();
            return r.getString(1);
        }
    }

    @Test
    void aSessionThatEndedMeanwhileIsNotSentTo() throws Exception {
        String ended = key("ended1");
        int sent = FakeServerApi.COA_CALLS.size();
        for (String action : List.of("/disconnect", "/change", "/close")) {
            assertTrue(answered(ended + action, "kind", "timeout", "minutes", "5", "send", "true")
                    .contains("problem=That session has ended, or is not there."), action);
            given().cookie(SessionTokens.COOKIE, session("ada")).redirects().follow(false).when()
                    .get("/sessions/" + ended + action).then().statusCode(303);
        }
        assertEquals(sent, FakeServerApi.COA_CALLS.size());
    }

    @Test
    void aChangeIsReviewedThenSentToTheSessionOrToAllOfItsUser() throws Exception {
        String key = key("open7");
        String ada = session("ada");
        try {
            FakeServerApi.COA_ANSWER.set("200 {\"sessions\":[{\"nas\":\"ap-hall-03\",\"result\":\"ack\"}]}");
            String bad = io.radiusward.console.TestForms.post(ada).formParam("kind", "timeout").formParam("minutes", "0")
                    .when().post("/sessions/" + key + "/change").then().statusCode(200).extract().asString();
            assertTrue(bad.contains("Minutes, from 1 to 525,600 (a year)"), bad);
            int sent = FakeServerApi.COA_CALLS.size();
            String review = io.radiusward.console.TestForms.post(ada).formParam("kind", "timeout").formParam("minutes", "5")
                    .when().post("/sessions/" + key + "/change").then().statusCode(200).extract().asString();
            assertTrue(review.contains("Session-Timeout = 300"), review);
            io.radiusward.console.TestForms.post(ada).formParam("kind", "timeout").formParam("value", "5")
                    .formParam("edit", "true").when().post("/sessions/" + key + "/change").then().statusCode(200);
            assertEquals(sent, FakeServerApi.COA_CALLS.size(), "nothing sent before the review is confirmed");
            assertTrue(answered(key + "/change", "kind", "timeout", "value", "5", "send", "true")
                    .contains("done=CoA-ACK from ap-hall-03"));
            assertEquals("Session-Timeout = 300", FakeServerApi.COA_BODIES.getLast());
            answered(key + "/change", "kind", "timeout", "value", "5", "send", "true", "all", "true");
            assertTrue(FakeServerApi.COA_CALLS.getLast().contains("user=firstname.lastname7"));

            FakeServerApi.COA_ANSWER.set("");
            assertTrue(answered(key + "/disconnect").contains("problem=" + Answer.NO_ANSWER));
            FakeServerApi.COA_ANSWER.set("400 {\"error\":\"no attribute X\"}");
            String refused = io.radiusward.console.TestForms.post(ada).formParam("confirmPassword", "ada")
                    .formParam("kind", "custom").formParam("custom", "X = 1").formParam("send", "true")
                    .when().post("/sessions/" + key + "/change").then().statusCode(200).extract().asString();
            assertTrue(refused.contains("no attribute X"), "on the form, to correct it: " + refused);
        } finally {
            FakeServerApi.COA_ANSWER.set(null);
        }
    }

    @Test
    void aSessionWithoutAUserIsChangedAloneOnly() throws Exception {
        change("UPDATE accounting_session SET user_name = NULL WHERE acct_session_id = 'OPEN-7'");
        String page = io.radiusward.console.TestForms.post(session("ada")).formParam("kind", "timeout")
                .formParam("minutes", "5").formParam("all", "true").when().post("/sessions/" + key("open7") + "/change")
                .then().statusCode(200).extract().asString();
        assertTrue(page.contains("A session without a user name: this one only"), page);
    }

    @Test
    void aBulkChangeIsRefusedOnItsFormAndAnUnknownRunIsSaid() {
        String ada = session("ada");
        String bad = io.radiusward.console.TestForms.post(ada).formParam("action", "change").formParam("vs", "default")
                .formParam("kind", "vlan").formParam("vlan", "4095").when().post("/sessions/bulk").then().statusCode(200)
                .extract().asString();
        assertTrue(bad.contains("A VLAN number from 1 to 4094"), bad);
        String count = io.radiusward.console.TestForms.post(ada).formParam("action", "disconnect")
                .formParam("q", "nobody-at-all").formParam("send", "true").formParam("confirmPassword", "ada").when()
                .post("/sessions/bulk").then().statusCode(200).extract().asString();
        assertTrue(count.contains("No session matches the filter any more."), count);
        assertTrue(given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when().get("/sessions/bulk/none")
                .then().statusCode(303).extract().header("Location").contains("No+such+bulk+action"));
        io.radiusward.console.TestForms.post(ada).when().post("/sessions/bulk/none/stop").then().statusCode(303);
        given().cookie(SessionTokens.COOKIE, ada).redirects().follow(false).when().get("/sessions/bulk?action=disconnect")
                .then().statusCode(303);
        assertTrue(get(ada, "/sessions/bulk?action=change&vs=default").contains("Change"));
    }

    @Test
    void whatIsNotThereOrIsNoValueIsNoErrorPage() {
        String ada = session("ada");
        for (String p : List.of("/sessions?selected=00000000-0000-0000-0000-000000000bad", "/sessions?selected=x",
                "/accounting?selected=x", "/accounting?selected=2026-12-01_x", "/accounting?session=x",
                "/accounting?selected=2026-12-01_00000000-0000-0000-0000-000000000bad", "/accounting?before=1",
                "/accounting?window=custom", "/accounting?window=custom&from=x&to=y", "/accounting/sessions?window=custom",
                "/accounting/sessions?page=9999", "/accounting/sessions?user=nobody", "/accounting/usage?from=x&to=y",
                "/accounting/usage?month=custom&from=2026-12-01", "/logins?selected=999999", "/logins?before=1",
                "/logins?window=custom&from=2026-12-02T00:00&to=2026-12-01T00:00", "/logins?q=%25%27%5C",
                "/sessions?q=%25%27%5C", "/accounting/sessions?q=%25%27%5C", "/accounting?q=%25%27%5C&part=true",
                "/sessions?q=999.1.1.1/8", "/accounting/sessions?q=1.2.3.4/40")) {
            assertTrue(get(ada, p).contains("</html>"), p);
        }
    }
}
