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
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** Active sessions over the sink's {@code accounting_session}, and a session's last login from {@code auth_log}. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class SessionsTest {

    private static final ZoneId UTC = ZoneId.of("UTC");

    @Test
    void openSessionsAreSearchedFilteredPagedAndCounted() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("sessions_test");
        int lobby = TacacsLog.fnv1a("ap-lobby-01");
        int floor = 4242; // a NAS entry with its own id
        Map<Integer, String> names = Map.of(lobby, "ap-lobby-01", floor, "ap-floor2-07");
        try {
            TestDatabase.sql(db, "CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                    + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, nas_ip inet,"
                    + " state smallint NOT NULL DEFAULT 0, close_cause smallint NOT NULL DEFAULT 0, terminate_cause"
                    + " integer, status_type smallint NOT NULL DEFAULT 1, session_seconds bigint, input_octets bigint NOT"
                    + " NULL, output_octets bigint NOT NULL, started_at timestamptz, last_received_at timestamptz NOT"
                    + " NULL, stopped_at timestamptz, quality_flags integer NOT NULL DEFAULT 0, projection_version bigint"
                    + " NOT NULL DEFAULT 1, nas_device text, acct_multi_session_id text, virtual_server text DEFAULT"
                    + " 'default');"
                    + " INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name,"
                    + " calling_station_id, framed_ip, nas_ip, input_octets, output_octets, started_at,"
                    + " last_received_at, stopped_at, virtual_server) VALUES"
                    + " ('00000000-0000-0000-0000-000000000001', " + lobby + ", '5F3A0C21-00000412', 'alice',"
                    + " 'F7-00-F5-B0-2B-3D', '10.20.172.54', '10.0.4.10', 352000000, 3600000000,"
                    + " now() - interval '3 hours', now() - interval '1 minute', null, 'default'),"
                    + " ('00000000-0000-0000-0000-000000000002', " + floor + ", 'A1', 'c.dupont', 'a4:83:e7:2c:19:b0',"
                    + " '10.22.186.22', '10.0.4.17', 10, 20, now() - interval '20 minutes', now(), null, 'harbour'),"
                    + " ('00000000-0000-0000-0000-000000000003', " + floor + ", 'A2', 'c.dupont', null, null, null, 0, 0,"
                    + " now() - interval '5 minutes', now(), null, 'harbour'),"
                    + " ('00000000-0000-0000-0000-000000000004', " + lobby + ", 'OLD', 'bob', null, null, null, 0, 0,"
                    + " now() - interval '2 days', now() - interval '1 day', now() - interval '1 day', 'default');"
                    + " CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT"
                    + " NULL, username text, calling_station_id text, reply text NOT NULL, reason text, virtual_server"
                    + " text NOT NULL DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius', command text,"
                    + " server_id integer, method text, nas_port_type text, store text, groups text, reply_summary text);"
                    + " INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, virtual_server, method,"
                    + " store, reply_summary) VALUES"
                    + " (now() - interval '4 hours', 'ap-lobby-01', 'alice', 'F7-00-F5-B0-2B-3D', 'Access-Accept',"
                    + " 'default', 'PAP', 'local', 'VLAN 110'),"
                    + " (now() - interval '3 hours', 'ap-lobby-01', 'alice', 'F7-00-F5-B0-2B-3D', 'Access-Accept',"
                    + " 'default', 'PEAP', 'sql', 'VLAN 120 · Session-Timeout 28800 s'),"
                    + " (now() - interval '2 hours', 'ap-lobby-01', 'alice', 'F7-00-F5-B0-2B-3D', 'Access-Reject',"
                    + " 'default', 'PEAP', 'sql', null),"
                    + " (now() - interval '1 hour', 'ap-lobby-01', 'alice', '00-00-00-00-00-01', 'Access-Accept',"
                    + " 'default', 'EAP-TLS', 'sql', 'VLAN 999')");
            try (Connection c = db.getConnection()) {
                assertEquals(List.of("A2", "A1", "5F3A0C21-00000412"), ids(c, filter("", "", "", ""), names),
                        "the open ones, newest first; not the ended one");
                assertEquals(List.of("5F3A0C21-00000412"), ids(c, filter("f700f5", "", "", ""), names),
                        "a MAC however it is written");
                assertEquals(List.of("A1"), ids(c, filter("A4:83:E7", "", "", ""), names));
                assertEquals(List.of("A1"), ids(c, filter("10.22.", "", "", ""), names), "an IP address");
                assertEquals(List.of("A1"), ids(c, filter("10.22.176.0/20", "", "", ""), names), "an address range");
                assertEquals(List.of("A1", "5F3A0C21-00000412"), ids(c, filter("10.16.0.0/12", "", "", ""), names));
                assertEquals(List.of(), ids(c, filter("10.23.0.0/16", "", "", ""), names), "none in that range");
                assertEquals(List.of("5F3A0C21-00000412", "A1", "A2"), ids(c, new Sessions.Filter("", "", "", "", 0,
                        "longest"), names), "the longest running first");
                assertEquals(List.of("5F3A0C21-00000412", "A1", "A2"), ids(c, new Sessions.Filter("", "", "", "", 0,
                        "traffic"), names), "the most traffic first");
                assertEquals(List.of("5F3A0C21-00000412"), ids(c, filter("0c21", "", "", ""), names), "a session ID");
                assertEquals(List.of("A2", "A1"), ids(c, filter("DUPONT", "", "", ""), names), "a user, ignoring case");
                assertEquals(List.of("A2", "A1"), ids(c, filter("", "harbour", "", ""), names));
                assertEquals(List.of("A2", "A1"), ids(c, filter("", "", "ap-floor2-07", ""), names),
                        "a NAS entry by its own id");
                assertEquals(List.of("5F3A0C21-00000412"), ids(c, filter("", "", "ap-lobby-01", ""), names),
                        "and by the id from its name");
                assertEquals(List.of("A2", "A1"), ids(c, filter("", "", "", "hour"), names));

                Sessions.Matching harbour = Sessions.matching(c, filter("", "harbour", "", ""), UTC, names, 10);
                assertEquals(List.of("00000000-0000-0000-0000-000000000003", "00000000-0000-0000-0000-000000000002"),
                        harbour.keys(), "the keys of the open sessions a filter matches, newest first");
                assertEquals(java.util.Set.of(floor), harbour.nasIds());
                assertEquals(2, Sessions.matching(c, filter("", "", "", ""), UTC, names, 1).keys().size(),
                        "one more than the most, to tell too many");
                List<Object> args = new ArrayList<>();
                String where = Sessions.where(filter("", "", "", ""), UTC, names, args);
                List<Sessions.Session> second = Sessions.sessions(c, where, args, names, 2, 2);
                assertEquals(List.of("5F3A0C21-00000412"), second.stream().map(Sessions.Session::sessionId).toList(),
                        "the second page of two");
                Sessions.Session alice = second.getFirst();
                assertEquals("ap-lobby-01", alice.nas());
                assertEquals("10.20.172.54", alice.ip());
                assertEquals("10.0.4.10", alice.nasIp());
                assertEquals("3.6 GB", alice.downText(), "output octets: to the user");
                assertEquals("352 MB", alice.upText());

                Sessions.LastLogin last = Sessions.lastLogin(c, LoginLog.columns(c), alice); // as the table has them
                assertEquals("PEAP", last.method(), "the latest accept of that user and device, not a reject or another"
                        + " device's");
                assertEquals("sql", last.store());
                assertEquals("VLAN 120 · Session-Timeout 28800 s", last.replySummary());
                Sessions.Session unnamed = ids(c, filter("", "harbour", "", ""), names).isEmpty() ? null
                        : Sessions.sessions(c, " WHERE session_key = ?", List.of(java.util.UUID.fromString(
                                "00000000-0000-0000-0000-000000000003")), names, 1, 0).getFirst();
                assertNull(Sessions.lastLogin(c, LoginLog.columns(c), unnamed), "no accept of c.dupont");
                assertNull(Sessions.lastLogin(c, new LoginLog.Columns(false, false, false, false, false, false, false), unnamed),
                        "an older log still answers");

                String csv = Sessions.csv(List.of(alice));
                assertTrue(csv.contains("alice,F7-00-F5-B0-2B-3D,10.20.172.54,ap-lobby-01,,default,5F3A0C21-00000412,"),
                        csv);
                assertTrue(csv.endsWith(",352000000,3600000000\r\n"), csv);
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA sessions_test CASCADE");
        }
    }

    @Test
    void durationsAndTrafficReadAsOperatorsSayThem() {
        assertEquals("40 s", Sessions.duration(Duration.ofSeconds(40)));
        assertEquals("12 m", Sessions.duration(Duration.ofMinutes(12)));
        assertEquals("3 h 04 m", Sessions.duration(Duration.ofMinutes(184)));
        assertEquals("2 d 5 h", Sessions.duration(Duration.ofHours(53)));
        assertEquals("0 s", Sessions.duration(Duration.ofSeconds(-5)), "a clock a little ahead");
        assertEquals("999 B", Sessions.bytes(999));
        assertEquals("1.0 KB", Sessions.bytes(1000));
        assertEquals("3.6 GB", Sessions.bytes(3_600_000_000L));
        assertEquals("120 MB", Sessions.bytes(120_000_000));
        assertEquals("—", new Sessions.Session("k", "n", null, null, null, null, null, null, null, null,
                Instant.now(), 0, 0, "default").durationText());
        assertEquals(4242, SessionsResource.nasId("ap-floor2-07", "4242"));
        assertEquals(TacacsLog.fnv1a("ap"), SessionsResource.nasId("ap", null));
        assertEquals(TacacsLog.fnv1a("ap"), SessionsResource.nasId("ap", "x"));
        assertEquals("q=a+b&nas=ap&page=2", SessionsResource.query(new Sessions.Filter("a b", "", "ap", "bogus", 9), 2));
        assertEquals("sort=traffic", SessionsResource.query(new Sessions.Filter("", "", "", "", 0, "traffic"), null));
        assertEquals("", new Sessions.Filter("", "", "", "", 0, "bogus").sort(), "an unknown order: the newest first");
        assertTrue(new Sessions.Filter("2001:db8::/48", "", "", "", 0).range());
        assertFalse(new Sessions.Filter("10.22.", "", "", "", 0).range(), "part of an address is a search, not a range");
    }

    private static Sessions.Filter filter(String q, String vs, String nas, String started) {
        return new Sessions.Filter(q, vs, nas, started, 0);
    }

    private static List<String> ids(Connection c, Sessions.Filter f, Map<Integer, String> names) throws Exception {
        List<Object> args = new ArrayList<>();
        String where = Sessions.where(f, UTC, names, args);
        return Sessions.sessions(c, where, args, names, 50, 0, f.orderBy()).stream().map(Sessions.Session::sessionId)
                .toList();
    }

    @Test
    void whereDevicesConnectedFiltersAndSearchesWhenTheSinkKeepsIt() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("sessions_where_test");
        int ap = TacacsLog.fnv1a("wlc-campus");
        Map<Integer, String> names = Map.of(ap, "wlc-campus");
        try {
            TestDatabase.sql(db, "CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                    + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, nas_ip inet,"
                    + " state smallint NOT NULL DEFAULT 0, close_cause smallint NOT NULL DEFAULT 0, terminate_cause"
                    + " integer, status_type smallint NOT NULL DEFAULT 1, session_seconds bigint, input_octets bigint NOT"
                    + " NULL, output_octets bigint NOT NULL, started_at timestamptz, last_received_at timestamptz NOT"
                    + " NULL, stopped_at timestamptz, quality_flags integer NOT NULL DEFAULT 0, projection_version bigint"
                    + " NOT NULL DEFAULT 1, nas_device text, acct_multi_session_id text, virtual_server text DEFAULT"
                    + " 'default', called_station_id text, nas_port_id text, nas_port_type integer, framed_ipv6_prefix"
                    + " inet, delegated_ipv6_prefix inet);"
                    + " INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name, framed_ip,"
                    + " input_octets, output_octets, started_at, last_received_at, called_station_id, nas_port_id,"
                    + " nas_port_type, delegated_ipv6_prefix) VALUES"
                    + " (gen_random_uuid(), " + ap + ", 'W1', 'c.dupont', '10.22.186.22', 1, 1, now(), now(),"
                    + " 'A4-83-E7-00-11-22:staff', 'wlan1', 19, null),"
                    + " (gen_random_uuid(), " + ap + ", 'W2', 'guest-1', '10.30.8.44', 1, 1, now(), now(),"
                    + " 'a4:83:e7:00:11:23:Lobby Wi-Fi', null, 19, null),"
                    + " (gen_random_uuid(), " + ap + ", 'E1', 'laptop-0412', null, 1, 1, now(), now(),"
                    + " 'A4-83-E7-00-11-24', 'Gi1/0/12', 15, '2001:db8:a:b00::/56'),"
                    + " (gen_random_uuid(), " + ap + ", 'V1', 'd.silva', '10.20.64.17', 1, 1, now(), now(),"
                    + " null, null, 5, null)");
            try (Connection c = db.getConnection()) {
                assertTrue(Sessions.connected(c));
                java.util.function.Function<Sessions.Filter, List<String>> ids = f -> {
                    try {
                        List<Object> args = new ArrayList<>();
                        String where = Sessions.where(f, UTC, names, args, true);
                        return Sessions.sessions(c, where, args, names, 50, 0, " ORDER BY acct_session_id")
                                .stream().map(Sessions.Session::sessionId).toList();
                    } catch (java.sql.SQLException e) {
                        throw new IllegalStateException(e);
                    }
                };
                assertEquals(List.of("W1"), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "staff", "")));
                assertEquals(List.of("W2"), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "Lobby Wi-Fi", "")),
                        "an SSID after a MAC written with colons, with a space of its own");
                assertEquals(List.of("W1", "W2"), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "", "wifi")));
                assertEquals(List.of("E1"), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "", "wired")));
                assertEquals(List.of("V1"), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "", "virtual")));
                assertEquals(List.of("E1"), ids.apply(new Sessions.Filter("2001:db8::/32", "", "", "", 0)),
                        "an IPv6 range finds the delegated prefix");
                assertEquals(List.of("V1"), ids.apply(new Sessions.Filter("10.20.64.0/20", "", "", "", 0)));
                assertEquals(List.of("staff", "Lobby Wi-Fi"), Sessions.ssids(c, "").stream().sorted(
                        java.util.Comparator.reverseOrder()).toList(), "the SSIDs, for the filter; none from a MAC alone");

                Sessions.Session e1 = Sessions.sessions(c, " WHERE acct_session_id = ?", List.of("E1"), names, 1, 0)
                        .getFirst();
                assertEquals("Wired", e1.kindText());
                assertEquals("Gi1/0/12", e1.nasPortId());
                assertEquals("2001:db8:a:b00::/56", e1.ipv6Prefix());
                assertEquals("A4-83-E7-00-11-24", e1.accessPoint());
                assertNull(e1.ssid());
                assertEquals(List.of(), ids.apply(new Sessions.Filter("", "", "", "", 0, "", "staff", "wired")));
                assertEquals(List.of("E1"), ids.apply(new Sessions.Filter("gi1/0/12", "", "", "", 0)),
                        "a port name, ignoring case");
                assertEquals(List.of("W2"), ids.apply(new Sessions.Filter("lobby", "", "", "", 0)), "an SSID");
                assertEquals("switch", e1.stationWord(), "a wired session's Called-Station-Id is its switch");
                assertEquals("access point", Sessions.sessions(c, " WHERE acct_session_id = ?", List.of("W1"), names,
                        1, 0).getFirst().stationWord());

                Sessions.Summary sum = Sessions.summary(c, names, true);
                assertEquals(List.of(new Sessions.Count("default", 4, "vs=default")), sum.virtualServers());
                assertEquals(List.of(new Sessions.Count("wlc-campus", 4, "nas=wlc-campus")), sum.nasClients());
                assertEquals(List.of(new Sessions.Count("Lobby Wi-Fi", 1, "ssid=Lobby+Wi-Fi"),
                        new Sessions.Count("staff", 1, "ssid=staff")), sum.ssids(), "each a link into the list");
                assertEquals(List.of(new Sessions.Count("Wi‑Fi", 2, "via=wifi"), new Sessions.Count("Wired", 1,
                        "via=wired"), new Sessions.Count("VPN and PPP", 1, "via=virtual")).stream()
                        .sorted(java.util.Comparator.comparing(Sessions.Count::label)).toList(),
                        sum.kinds().stream().sorted(java.util.Comparator.comparing(Sessions.Count::label)).toList());
                assertTrue(Sessions.summary(c, names, false).ssids().isEmpty(), "an older sink: no SSIDs or kinds");
                TestDatabase.sql(db, "UPDATE accounting_session SET nas_port_type = NULL WHERE acct_session_id = 'V1'");
                assertEquals(new Sessions.Count("other or not reported", 1, null),
                        Sessions.summary(c, names, true).kinds().getLast(), "the column adds up to the total");

                Map<Integer, String> many = Map.of(1, "local", 2, "lobby-ap-1", 3, "lobby-ap-2", 4, "core-sw");
                assertEquals(List.of(1), Sessions.nasIds("local", many));
                assertEquals(List.of(2, 3), Sessions.nasIds("LOBBY", many), "a name typed in part: those it starts");
                assertEquals(List.of(TacacsLog.fnv1a("nowhere")), Sessions.nasIds("nowhere", many));
                assertEquals("NAS client local", Sessions.nasWords("local", many.values()));
                assertEquals("NAS clients starting with “lob”", Sessions.nasWords("lob", many.values()));
                assertEquals("no NAS client named “zz”", Sessions.nasWords("zz", many.values()));

                List<Object> none = new ArrayList<>();
                assertTrue(Sessions.where(new Sessions.Filter("", "", "", "", 0, "", "staff", ""), UTC, names, none,
                        false).contains("AND false"), "a sink without the columns: an SSID filter matches nothing");
            }
        } finally {
            TestDatabase.sql(db, "DROP SCHEMA sessions_where_test CASCADE");
        }
    }
}
