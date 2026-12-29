/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.session.SessionTokens;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The Overview's figures over a real login log and sessions. */
@QuarkusTest
@TestProfile(OverviewDatabaseTest.WithAuthLog.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class OverviewDatabaseTest {

    static final String SCHEMA = "overview_it";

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
                        // 12 Wi-Fi logins this hour, 4 of them rejected; one of no kind; 3 VPN rejects 2 days ago
                        + " INSERT INTO auth_log (authdate, nas, username, reply, reason, nas_port_type) SELECT now() - g *"
                        + " interval '1 minute', 'ap-hall-03', 'j.meyer', CASE WHEN g <= 4 THEN 'Access-Reject' ELSE"
                        + " 'Access-Accept' END, CASE WHEN g <= 3 THEN 'wrong password' WHEN g = 4 THEN 'a & b' END,"
                        + " 'Wireless-802.11' FROM generate_series(1, 12) g;"
                        + " INSERT INTO auth_log (authdate, nas, username, reply) VALUES (now(), 'ap-hall-03', 'x',"
                        + " 'Access-Accept');"
                        + " INSERT INTO auth_log (authdate, nas, username, reply, reason, nas_port_type) SELECT now() -"
                        + " interval '2 days', 'vpn-gw-2', 's.okafor', 'Access-Reject', 'reason ' || g, 'Virtual' FROM"
                        + " generate_series(1, 8) g;"
                        // a command somebody ran on a switch is no login
                        + " INSERT INTO auth_log (authdate, nas, username, reply, protocol, command) VALUES (now(), 'sw',"
                        + " 'm.novak', 'Access-Reject', 'tacacs', 'show version');"
                        + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                        + " acct_session_id text, close_cause smallint NOT NULL DEFAULT 0, started_at timestamptz,"
                        + " last_received_at timestamptz NOT NULL, stopped_at timestamptz, virtual_server text);"
                        // 3 open; 30 ended today, half of them without their Stop
                        + " INSERT INTO accounting_session SELECT md5('o' || g)::uuid, 77, 'o' || g, 0, now(), now(), NULL,"
                        + " 'default' FROM generate_series(1, 3) g;"
                        + " INSERT INTO accounting_session SELECT md5('e' || g)::uuid, 77, 'e' || g, CASE WHEN g % 2 = 0"
                        + " THEN " + VirtualServerAccounting.IDLE_TIMEOUT + " ELSE 1 END, now(), now(), now() - interval"
                        + " '2 hours', 'default' FROM generate_series(1, 30) g;");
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

    @Inject
    Overview overview;

    @Inject
    VirtualServerAccounting accounting;

    @Inject
    io.radiusward.console.accounting.AccountingDatabase db;

    private static String get(String who, String path) {
        return given().cookie(SessionTokens.COOKIE, session(who)).when().get(path).then().statusCode(200).extract()
                .asString();
    }

    @Test
    void theKindsOfTheHourAddUpAndTheUnnamedOneHasNoLink() {
        LoginBreakdown hour = overview.logins("hour", ZoneOffset.UTC).shown();
        assertEquals(13, hour.counts().logins());
        assertEquals("[Wi\u2011Fi 12/4, Not said by the device 1/0]", hour.kinds().stream()
                .map(k -> k.name() + " " + k.logins() + "/" + k.rejected()).toList().toString());
        assertTrue(hour.kinds().getFirst().high());
        assertEquals("33.3 %", hour.kinds().getFirst().rejectedText());
        assertEquals(100, hour.kinds().getFirst().tenths());
        assertEquals(10, hour.kinds().getLast().tenths());
    }

    @Test
    void theWeekNamesSixReasonsAndCountsTheRest() {
        LoginBreakdown week = overview.logins("7d", ZoneOffset.UTC).shown();
        assertEquals(LoginBreakdown.REASONS, week.reasons().size());
        assertEquals("wrong password", week.reasons().getFirst().text());
        assertEquals(12, week.reasons().stream().mapToLong(LoginBreakdown.Reason::rejects).sum() + week.otherReasons());
    }

    @Test
    void todayIsComparedWithYesterdayUntilTheSameTime() throws Exception {
        java.time.Instant midnight = java.time.LocalDate.of(2026, 3, 10).atStartOfDay(ZoneOffset.UTC).toInstant();
        try (Connection c = db.connection(); Statement s = c.createStatement()) {
            // yesterday: 2 before nine, 5 late in the evening; today: 1; the day before yesterday: 1
            s.execute("INSERT INTO auth_log (authdate, nas, reply) SELECT t::timestamptz, 'n', 'Access-Reject' FROM unnest(ARRAY["
                    + "'2026-03-09 08:00Z','2026-03-09 08:59Z','2026-03-09 22:00Z','2026-03-09 22:01Z','2026-03-09 22:02Z',"
                    + "'2026-03-09 22:03Z','2026-03-09 22:04Z','2026-03-10 08:00Z','2026-03-08 23:00Z']) t");
            LoginStatistics.Counts today = LoginStatistics.counts(c, LoginColumns.of(c),
                    new LoginFilter("", "", "", "", "", "", "today", null, null, null), midnight,
                    midnight.plusSeconds(9 * 3600));
            assertEquals(1, today.logins());
            assertEquals(2, today.loginsBefore());
            assertEquals(2, today.rejectedHourBefore());
            s.execute("DELETE FROM auth_log WHERE nas = 'n'");
        }
    }

    @Test
    void theTilesTheChartAndTheServersFollowTheChosenTime() {
        String page = get("vera", "/?window=7d");
        assertTrue(page.contains("<a href=\"/logins?window=7d\">21</a>"), page);
        assertTrue(page.contains("<a href=\"/logins?result=rejected&amp;window=7d\">57 %</a>"), page);
        assertTrue(page.contains("/logins?vs=default&amp;result=rejected&amp;window=7d"), page);
        assertEquals(28, page.split("bar-hit", -1).length - 1);
    }

    @Test
    void aReasonsLinkOpensThoseLogins() {
        String page = get("vera", "/");
        assertTrue(page.contains("reason=a+%26+b&amp;window=hour"), page);
        String log = given().urlEncodingEnabled(false).cookie(SessionTokens.COOKIE, session("vera")).when()
                .get("/logins?result=rejected&reason=a+%26+b&window=hour").then().statusCode(200).extract().asString();
        assertTrue(log.contains("a &amp; b"), log);
        assertTrue(log.contains("ap-hall-03"), log);
    }

    @Test
    void openSessionsAndLostStopsAreShown() {
        Overview.Reading now = overview.read();
        assertEquals(3, now.sessions());
        Overview.Row first = Overview.servers(now, overview.logins("hour", ZoneOffset.UTC).shown()).rows().getFirst();
        assertEquals("default", first.now().name());
        assertEquals(3, first.now().sessions());
        assertEquals(new LoginBreakdown.OfServer(13, 4), first.logins());
        assertEquals(new VirtualServerAccounting.Health(3, 13, 4), accounting.health().get("default"));
        assertTrue(now.attention().stream().anyMatch(a -> a.title().equals("A NAS client no longer registered lost 50 % of its Stops in 24 hours")
                && a.severity() == Attention.Severity.BAD), now.attention().toString());
    }
}
