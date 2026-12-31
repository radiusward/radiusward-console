/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/** The traced logins as PostgreSQL finds them: one a conversation, and the same step for a reason as the page shows. */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class TraceLogTest {

    static final String CREATE = "CREATE TABLE auth_trace (id bigserial PRIMARY KEY, traced_at timestamptz NOT NULL"
            + " DEFAULT now(), server_id integer NOT NULL DEFAULT 1, virtual_server text NOT NULL DEFAULT 'default',"
            + " condition_id text, username text, calling_station_id text, nas text, decision text NOT NULL, micros"
            + " bigint NOT NULL DEFAULT 100, request text, steps jsonb NOT NULL, reply text, conversation text, round"
            + " integer, protocol text NOT NULL DEFAULT 'radius')";

    private static void add(Connection c, String trace, String user, String mac, String nas, String decision,
            String conversation, Integer round, String stage, String text) throws Exception {
        try (PreparedStatement st = c.prepareStatement("INSERT INTO auth_trace (condition_id, username,"
                + " calling_station_id, nas, decision, conversation, round, steps) VALUES (?,?,?,?,?,?,?,?::jsonb)")) {
            st.setString(1, trace);
            st.setString(2, user);
            st.setString(3, mac);
            st.setString(4, nas);
            st.setString(5, decision);
            st.setString(6, conversation);
            st.setObject(7, round);
            st.setString(8, new JsonArray().add(new JsonObject().put("stage", stage).put("text", text)).encode());
            st.executeUpdate();
        }
    }

    private static List<String> users(Connection c, String q, String result, String stop, String trace) throws Exception {
        TraceLog.Page p = TraceLog.read(c, new TraceLog.Filter(q, "", result, stop, "", trace, null), ZoneOffset.UTC);
        return p.rows().stream().map(r -> r.last().user()).toList();
    }

    @Test
    void oneRowALoginFoundByWhoWhereResultStepAndTrace() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("trace_log_test");
        try (Connection c = db.getConnection()) {
            assertEquals(0, TraceLog.read(c, new TraceLog.Filter("", "", "", "", "", "", null), ZoneOffset.UTC).rows().size(),
                    "no trace was ever kept: no table yet");
            TestDatabase.sql(db, CREATE);
            add(c, "t1", "alice", "3C-22-FB-91-0E-4A", "ap-1", "Access-Challenge", "e1", 1, "eap",
                    "EAP identity alice: a new conversation, EAP-TLS offered first");
            add(c, "t2", "bob", null, "vpn-1", "Access-Accept", null, null, "store", "user found in store local");
            add(c, "t1", "alice", "3C-22-FB-91-0E-4A", "ap-1", "Access-Reject", "e1", 2, "decision",
                    "TLS handshake failed: x");
            add(c, "t1", "carol", "aa_bb", "ap-1", "Access-Challenge", "e2", 1, "eap", "EAP round 1 of PEAP: …");
            add(c, null, "carol", "aa_bb", "ap-1", "abandoned", "e2", 2, "eap",
                    "EAP abandoned in the TLS handshake (did the device trust the server certificate?); …");
            add(c, "t3", "dora", null, "ap-2", "Access-Challenge", "e3", 1, "eap", "EAP round 1 of PEAP: …");

            assertEquals(List.of("dora", "carol", "alice", "bob"), users(c, "", "", "", ""), "newest first, one a login");
            TraceLog.Row alice = TraceLog.read(c, new TraceLog.Filter("alice", "", "", "", "", "", null), ZoneOffset.UTC)
                    .rows().getFirst();
            assertEquals(2, alice.login().rounds());
            assertEquals("EAP-TLS", alice.login().method());
            assertEquals("TLS handshake", alice.stopped());

            assertEquals(List.of("alice"), users(c, "3c:22:fb", "", "", ""), "a MAC in another notation, in part");
            assertEquals(List.of("carol"), users(c, "aa_bb", "", "", ""));
            assertEquals(List.of(), users(c, "ali_e", "", "", ""), "an underscore is no wildcard");
            assertEquals(List.of(), users(c, "a%e", "", "", ""));
            assertEquals(List.of("bob"), users(c, "VPN", "", "", ""), "a NAS client");
            assertEquals(List.of("bob"), users(c, "", "accepted", "", ""));
            assertEquals(List.of("carol", "alice"), users(c, "", "refused", "", ""), "one going on is not refused");
            assertEquals(List.of("carol", "alice"), users(c, "", "", "tls", ""));
            assertEquals(List.of(), users(c, "", "", "eap", ""), "abandoned in the handshake is TLS, not EAP");
            assertEquals(List.of("carol", "alice"), users(c, "", "", "", "t1"),
                    "an abandoned login's ending names no trace: its rounds do");
            assertEquals(Map.of("t1", 2L, "t2", 1L), TraceLog.caught(c, List.of("t1", "t2", "t9")), "logins, not rounds");
        } finally {
            TestDatabase.sql(db, "DROP TABLE IF EXISTS auth_trace");
        }
    }

    /** The list's filter and the page's red line come from the same words, read by PostgreSQL and by Java. */
    @Test
    void postgresFilesEachReasonAsThePageDoes() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("trace_stop_test");
        try (Connection c = db.getConnection()) {
            TestDatabase.sql(db, CREATE);
            List<String> reasons = List.of("user not in any store: x", "wrong password", "TOTP needs PAP",
                    "CHAP not allowed for the user's store", "TLS could not begin: x", "EAP method failed",
                    "client certificate revoked", "no client certificate", "server certificate refused by the device",
                    "outside Login-Time Al", "Auth-Type := Reject", "IP pool unavailable: vpn",
                    "denied by show-only of line 7", "something new");
            for (String r : reasons) {
                add(c, "t", r, null, "n", "Access-Reject", null, null, "decision", r);
            }
            add(c, "t", "credentials or method rejected", null, "n", "Access-Reject", null, null, "check",
                    "credentials or method rejected");
            for (TraceView.Stop s : TraceView.Stop.values()) {
                List<String> found = users(c, "", "", s.stage, "");
                assertFalse(found.isEmpty(), s.stage);
                assertTrue(found.stream().allMatch(r -> TraceView.Stop.of(r) == s), s + ": " + found);
            }
            assertEquals(1, users(c, "", "", "", "").stream().filter(r -> TraceView.Stop.of(r) == null).count());
        } finally {
            TestDatabase.sql(db, "DROP TABLE IF EXISTS auth_trace");
        }
    }

    @Test
    void olderPagesFollowWithoutGapsOrRepeats() throws Exception {
        PGSimpleDataSource db = TestDatabase.empty("trace_pages_test");
        try (Connection c = db.getConnection()) {
            TestDatabase.sql(db, CREATE);
            for (int i = 0; i < TraceLog.PAGE + 3; i++) {
                add(c, "t", "u" + i, null, "n", "Access-Challenge", "e" + i, 1, "eap", "EAP round 1 of PEAP: …");
                add(c, "t", "u" + i, null, "n", "Access-Accept", "e" + i, 2, "store", "found");
            }
            TraceLog.Page first = TraceLog.read(c, new TraceLog.Filter("", "", "", "", "", "", null), ZoneOffset.UTC);
            assertEquals(TraceLog.PAGE, first.rows().size(), "a page of logins, not of rounds");
            assertTrue(first.more());
            TraceLog.Page next = TraceLog.read(c, new TraceLog.Filter("", "", "", "", "", "",
                    first.rows().getLast().id()), ZoneOffset.UTC);
            assertEquals(List.of("u2", "u1", "u0"), next.rows().stream().map(r -> r.last().user()).toList());
            assertFalse(next.more());
        } finally {
            TestDatabase.sql(db, "DROP TABLE IF EXISTS auth_trace");
        }
    }
}
