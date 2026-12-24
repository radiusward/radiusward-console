/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The Login log's queries over the authentication log ({@code auth_log}), in PostgreSQL. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class LoginLogTest {

    private static LoginLog.Filter filter(String q, String vs, String kind, String result, String reason, Long before) {
        return new LoginLog.Filter(q, vs, "", kind, result, reason, "hour", null, null, before);
    }

    @Test
    void loginsAreSearchedFilteredPagedAndCounted() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("login_log_test");
        TestDatabase.sql(db, "CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT"
                + " NULL, username text, calling_station_id text, reply text NOT NULL, reason text, virtual_server text NOT"
                + " NULL DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius', command text, server_id integer,"
                + " method text, nas_port_type text, store text, groups text, reply_summary text, one_time_code boolean,"
                + " nas_port_id text, called_station_id text);"
                + " INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, virtual_server,"
                + " protocol, command) VALUES"
                + " (now() - interval '90 minutes', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                + " 'wrong password', 'default', 'radius', null),"
                + " (now() - interval '50 minutes', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Accept', null,"
                + " 'default', 'radius', null),"
                + " (now() - interval '20 minutes', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                + " 'outside Login-Time', 'default', 'radius', null),"
                + " (now() - interval '10 minutes', 'ap-lobby-01', '7a1e4c09b25d', '7A:1E:4C:09:B2:5D', 'Access-Reject',"
                + " 'user not in any store', 'harbour-guests', 'radius', null),"
                + " (now() - interval '5 minutes', 'core-sw', 'm.novak', '10.8.0.14', 'Access-Reject', 'wrong password',"
                + " 'default', 'tacacs', null),"
                + " (now() - interval '4 minutes', 'core-sw', 'm.novak', '10.8.0.14', 'Access-Reject', 'TACACS+"
                + " authorization of reload: denied', 'default', 'tacacs', 'reload')");
        Instant now = Instant.now();
        Instant hour = now.minusSeconds(3600);
        try (Connection c = db.getConnection()) {
            List<LoginLog.Login> all = LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "", "", "", null), hour, now, 50);
            assertEquals(List.of("m.novak", "7a1e4c09b25d", "j.meyer", "j.meyer"), all.stream().map(LoginLog.Login::user)
                    .toList(), "the last hour's logins, newest first; not a TACACS+ command");
            assertTrue(all.getFirst().tacacs());
            assertEquals(LoginLog.Columns.ALL, LoginLog.columns(c), "a table of today's servers has every column");
            assertEquals("harbour-guests", all.get(1).virtualServer());

            assertEquals(1, LoginLog.logins(c, LoginLog.Columns.ALL, filter("7a-1e-4c", "", "", "", "", null), hour, now, 50).size(),
                    "a MAC however it is written");
            assertEquals(2, LoginLog.logins(c, LoginLog.Columns.ALL, filter("MEYER", "", "", "", "", null), hour, now, 50).size(),
                    "a user, ignoring case");
            assertEquals(1, LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "harbour-guests", "", "", "", null), hour, now, 50).size());
            assertEquals(1, LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "tacacs", "", "", null), hour, now, 50).size());
            List<LoginLog.Login> denied = LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "commands", "", "", null),
                    hour, now, 50);
            assertEquals(List.of("TACACS+ authorization of reload: denied"), denied.stream().map(LoginLog.Login::reason)
                    .toList(), "the TACACS+ commands, not the logins");
            assertEquals(0, LoginLog.logins(c, new LoginLog.Columns(true, false, false, false, false, false, false),
                    filter("", "", "commands", "", "", null), hour, now, 50).size(), "a log without commands has none");
            assertEquals(3, LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "", "rejected", "", null), hour, now, 50).size());
            assertEquals(1, LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "", "", "outside Login-Time", null), hour, now, 50).size());
            List<LoginLog.Login> page = LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "", "", "", null), hour, now, 2);
            assertEquals(2, LoginLog.logins(c, LoginLog.Columns.ALL, filter("", "", "", "", "", page.getLast().id()), hour, now, 50).size(),
                    "the older ones after the page");

            LoginLog.Counts counts = LoginLog.counts(c, LoginLog.Columns.ALL, now, "");
            assertEquals(4, counts.logins());
            assertEquals(3, counts.rejected());
            assertEquals(1, counts.rejectedHourBefore());
            assertEquals("outside Login-Time", counts.topReason(), "a tie of one each: the first by name");
            assertEquals(1, counts.topReasonCount());
            assertEquals("25.0 %", counts.acceptedShare());
            assertEquals("▲ 200 % on the hour before", counts.trend());
            assertEquals(List.of("ap-hall-03", "ap-lobby-01", "core-sw"),
                    LoginLog.distinct(c, LoginLog.Columns.ALL, "nas", filter("", "", "", "", "", null), hour, now, "true"));
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA login_log_test CASCADE");
        }
    }

    @Test
    void theNewFactsAreReadAndAnOlderTableWithoutThemStillWorks() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("login_log_old_test");
        try {
            TestDatabase.sql(db, "CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas"
                    + " text NOT NULL, username text, calling_station_id text, reply text NOT NULL, reason text,"
                    + " virtual_server text NOT NULL DEFAULT 'default');"
                    + " INSERT INTO auth_log (authdate, nas, username, reply, reason) VALUES (now(), 'ap-1', 'alice',"
                    + " 'Access-Reject', 'credentials or method rejected')");
            Instant now = Instant.now();
            try (Connection c = db.getConnection()) {
                LoginLog.Columns old = LoginLog.columns(c);
                assertEquals(new LoginLog.Columns(false, false, false, false, false, false, false), old, "a table from before them");
                List<LoginLog.Login> rows = LoginLog.logins(c, old, filter("", "", "", "", "", null),
                        now.minusSeconds(3600), now.plusSeconds(1), 50);
                assertEquals(1, rows.size(), "still read");
                assertEquals("radius", rows.getFirst().protocol());
                assertEquals(null, rows.getFirst().serverId());
                assertEquals(0, LoginLog.logins(c, old, filter("", "", "tacacs", "", "", null), now.minusSeconds(3600),
                        now.plusSeconds(1), 50).size(), "no TACACS+ rows in a log that marks none");
                assertEquals(1, LoginLog.counts(c, old, now.plusSeconds(1), "").logins());

                TestDatabase.sql(db, "ALTER TABLE auth_log ADD COLUMN protocol text NOT NULL DEFAULT 'radius',"
                        + " ADD COLUMN command text, ADD COLUMN server_id integer, ADD COLUMN method text,"
                        + " ADD COLUMN nas_port_type text;"
                        + " INSERT INTO auth_log (authdate, nas, username, reply, reason, server_id, method, nas_port_type)"
                        + " VALUES (now(), 'ap-1', 'bob', 'Access-Reject', 'wrong password', 2, 'PEAP', 'Wireless-802.11')");
                LoginLog.Login bob = LoginLog.logins(c, LoginLog.columns(c), filter("bob", "", "", "", "", null),
                        now.minusSeconds(3600), Instant.now().plusSeconds(1), 50).getFirst();
                assertEquals(2, bob.serverId(), "which server answered");
                assertEquals("PEAP", bob.method());
                assertEquals("Wireless-802.11", bob.nasPortType());
                assertEquals("wrong password", bob.reason());
                assertEquals(null, bob.store(), "not recorded by that server yet");

                TestDatabase.sql(db, "ALTER TABLE auth_log ADD COLUMN store text, ADD COLUMN groups text,"
                        + " ADD COLUMN reply_summary text;"
                        + " INSERT INTO auth_log (authdate, nas, username, reply, store, groups, reply_summary)"
                        + " VALUES (now(), 'ap-1', 'carol', 'Access-Accept', 'sql', 'staff,vpn', 'VLAN 120')");
                LoginLog.Columns now2 = LoginLog.columns(c);
                assertEquals(new LoginLog.Columns(true, true, true, true, true, true, false), now2,
                        "what decided: all three together");
                assertEquals(0, LoginLog.logins(c, now2, new LoginLog.Filter("", "", "", "", "without-code", "", "hour",
                        null, null, null), now.minusSeconds(3600), Instant.now().plusSeconds(1), 50).size(),
                        "a log without the column says nothing of codes");
                TestDatabase.sql(db, "ALTER TABLE auth_log ADD COLUMN one_time_code boolean;"
                        + " INSERT INTO auth_log (authdate, nas, username, reply, one_time_code) VALUES"
                        + " (now(), 'ap-1', 'dan', 'Access-Accept', false), (now(), 'ap-1', 'eva', 'Access-Accept', true)");
                assertEquals(new LoginLog.Columns(true, true, true, true, true, true, true), LoginLog.columns(c),
                        "without where the device connected yet");
                TestDatabase.sql(db, "ALTER TABLE auth_log ADD COLUMN nas_port_id text, ADD COLUMN called_station_id text");
                LoginLog.Columns all = LoginLog.columns(c);
                assertEquals(LoginLog.Columns.ALL, all);
                List<LoginLog.Login> without = LoginLog.logins(c, all, new LoginLog.Filter("", "", "", "", "without-code",
                        "", "hour", null, null, null), now.minusSeconds(3600), Instant.now().plusSeconds(1), 50);
                assertEquals(List.of("dan"), without.stream().map(LoginLog.Login::user).toList(),
                        "accepted without a one-time code only");
                assertEquals(Boolean.FALSE, without.getFirst().oneTimeCode());
                LoginLog.Login carol = LoginLog.logins(c, now2, filter("carol", "", "", "", "", null),
                        now.minusSeconds(3600), Instant.now().plusSeconds(1), 50).getFirst();
                assertEquals("sql", carol.store());
                assertEquals("staff, vpn", carol.groupsText());
                assertEquals("VLAN 120", carol.replySummary());
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA login_log_old_test CASCADE");
        }
    }

    @Test
    void kindsByHowTheDeviceConnectedAWindowsCountsAndTheExport() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("login_log_kinds_test");
        TestDatabase.sql(db, "CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT"
                + " NULL, username text, calling_station_id text, reply text NOT NULL, reason text, virtual_server text NOT"
                + " NULL DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius', command text, server_id integer,"
                + " method text, nas_port_type text, store text, groups text, reply_summary text, one_time_code boolean,"
                + " nas_port_id text, called_station_id text);"
                + " INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, protocol, command,"
                + " method, nas_port_type) VALUES"
                + " (now() - interval '3 days', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                + " 'wrong password', 'radius', null, 'PEAP', 'Wireless-802.11'),"
                + " (now() - interval '2 days', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Accept', null,"
                + " 'radius', null, 'PEAP', 'Wireless-802.11'),"
                + " (now() - interval '9 days', 'ap-hall-03', 'j.meyer', '3C-22-FB-91-0E-4A', 'Access-Reject',"
                + " 'wrong password', 'radius', null, 'PEAP', 'Wireless-802.11'),"
                + " (now() - interval '1 day', 'access-sw-3', '84-63-b0-e4-b2-ba', '84:63:B0:E4:B2:BA', 'Access-Accept',"
                + " null, 'radius', null, 'PAP', 'Ethernet'),"
                + " (now() - interval '1 day', 'access-sw-3', 'laptop-0412', '11:22:33:44:55:66', 'Access-Accept',"
                + " null, 'radius', null, 'EAP-TLS', 'Ethernet'),"
                + " (now() - interval '1 day', 'vpn-gw-2', 's.okafor', '198.51.100.7', 'Access-Reject',"
                + " 'credentials or method rejected', 'radius', null, 'PAP', 'Virtual'),"
                + " (now() - interval '1 day', 'core-sw', 'm.novak', '10.8.0.14', 'Access-Accept', 'TACACS+"
                + " authorization of show version: permitted', 'tacacs', 'show version', null, null)");
        Instant now = Instant.now();
        Instant week = now.minus(java.time.Duration.ofDays(7));
        try (Connection c = db.getConnection()) {
            java.util.function.Function<String, List<String>> kind = k -> {
                try {
                    return LoginLog.logins(c, LoginLog.Columns.ALL, new LoginLog.Filter("", "", "", k, "", "", "7d", null,
                            null, null), week, now, 50).stream().map(LoginLog.Login::user).toList();
                } catch (java.sql.SQLException e) {
                    throw new IllegalStateException(e);
                }
            };
            assertEquals(List.of("j.meyer", "j.meyer"), kind.apply("wifi"));
            TestDatabase.sql(db, "UPDATE auth_log SET called_station_id = 'A4-83-E7-00-11-22:staff',"
                    + " nas_port_id = 'wlan1' WHERE username = 'j.meyer'");
            assertTrue(LoginLog.columns(c).where(), "today's table says where the device connected");
            LoginLog.Login at = LoginLog.logins(c, LoginLog.columns(c), new LoginLog.Filter("j.meyer", "", "", "", "",
                    "", "7d", null, null, null), week, now, 50).getFirst();
            assertEquals("A4-83-E7-00-11-22", at.accessPoint());
            assertEquals("staff", at.ssid());
            assertEquals("wlan1", at.nasPortId());
            assertEquals(List.of("laptop-0412", "84-63-b0-e4-b2-ba"), kind.apply("wired"));
            assertEquals(List.of("s.okafor"), kind.apply("virtual"), "VPN and PPP: NAS-Port-Type Virtual");
            assertEquals(List.of("84-63-b0-e4-b2-ba"), kind.apply("mac"), "its MAC as user name, written either way");
            assertEquals(List.of("m.novak"), kind.apply("commands"));
            LoginLog.Login command = LoginLog.logins(c, LoginLog.Columns.ALL, new LoginLog.Filter("", "", "", "commands",
                    "", "", "7d", null, null, null), week, now, 50).getFirst();
            assertTrue(command.commandCheck() && command.accepted(), "a permitted command is listed, as a command");
            assertEquals("show version", command.command());
            assertTrue(LoginLog.logins(c, LoginLog.Columns.ALL, new LoginLog.Filter("", "", "", "mac", "", "", "7d",
                    null, null, null), week, now, 50).getFirst().macLogin());

            LoginLog.Filter all7 = new LoginLog.Filter("", "", "", "", "", "", "7d", null, null, null);
            assertEquals(5, LoginLog.total(c, LoginLog.Columns.ALL, all7, week, now), "the logins in 7 days, not the"
                    + " one 9 days ago or the command");
            LoginLog.Counts counts = LoginLog.counts(c, LoginLog.Columns.ALL, week, now, "");
            assertEquals(5, counts.logins(), "the tiles count the chosen time, not the last hour");
            assertEquals(2, counts.rejected());
            assertEquals(1, counts.rejectedHourBefore(), "the 7 days before");
            assertEquals("▲ 100 % on the 7 days before", counts.trend(all7.previousText()));
            assertEquals("in 7 days", all7.windowText());
            assertEquals("5 entries", new LoginLog.Page(List.of(), false, null, List.of(), List.of(), false, null, 5)
                    .totalText());
            assertEquals("10,000+ entries", new LoginLog.Page(List.of(), false, null, List.of(), List.of(), false, null,
                    10_001).totalText());
            assertTrue(new LoginLog.Filter("", "", "", "", "", "", "custom", null, null, null).customWithoutDates());

            String csv = LoginLog.csv(LoginLog.logins(c, LoginLog.Columns.ALL, all7, week, now, 50));
            assertTrue(csv.startsWith("time,user,device,nas,virtual_server,protocol,method,nas_port_type,result,reason,")
                    && csv.contains(",s.okafor,198.51.100.7,vpn-gw-2,default,radius,PAP,Virtual,reject,credentials or"
                            + " method rejected,"), csv);
            assertEquals(6, csv.split("\r\n").length, "a header and five logins");
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA login_log_kinds_test CASCADE");
        }
    }

    @Test
    void eachCommonRejectSaysWhatToDoNext() {
        assertTrue(LoginLog.hintFor("credentials or method rejected").contains("Test this login"));
        assertTrue(LoginLog.hintFor("wrong password").contains("old password saved"));
        assertTrue(LoginLog.hintFor("user not in any store").contains("stores the virtual server uses"));
        assertTrue(LoginLog.hintFor("CHAP not allowed for the user's store").contains("form this method cannot check"));
        assertTrue(LoginLog.hintFor("outside Login-Time Wk0800-1800").contains("Login-Time"));
        assertTrue(LoginLog.hintFor("identity store unavailable: sql").contains("did not answer"));
        assertTrue(LoginLog.hintFor("wrong TOTP code").contains("one-time code"));
        assertEquals(null, LoginLog.hintFor("something new"), "nothing made up for a reason it does not know");
    }

    @Test
    void theAccessPointAndSsidAreReadAsAccessPointsWriteThem() {
        java.util.function.Function<String, LoginLog.Login> at = called -> new LoginLog.Login(1, Instant.now(), "u", null,
                "ap", "default", "radius", true, null, null, null, null, null, null, null, null, null, null, called);
        assertEquals("staff", at.apply("A4-83-E7-00-11-22:staff").ssid());
        assertEquals("A4-83-E7-00-11-22", at.apply("A4-83-E7-00-11-22:staff").accessPoint());
        assertEquals("guest wifi", at.apply("a4:83:e7:00:11:22:guest wifi").ssid(), "a MAC written with colons");
        assertEquals("A4-83-E7-00-11-22", at.apply("a4:83:e7:00:11:22:guest wifi").accessPoint(),
                "written one way, however the access point sent it");
        assertEquals("Lobby:2", at.apply("a483e7001122:Lobby:2").ssid(), "an SSID with a colon of its own");
        assertNull(at.apply("A4-83-E7-00-11-22").ssid(), "a switch's MAC alone: no SSID");
        assertEquals("A4-83-E7-00-11-22", at.apply("A4-83-E7-00-11-22").accessPoint());
        assertNull(at.apply("10.0.0.1:3799").ssid(), "not a MAC: nothing made up");
        assertNull(at.apply(null).accessPoint());
        assertFalse(at.apply(null).where());
    }
}
