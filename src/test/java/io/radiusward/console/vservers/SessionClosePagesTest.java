/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.session;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.inject.Inject;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.TestForms;
import io.radiusward.console.session.SessionTokens;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Closing a session its NAS no longer has (ADR 0082): offered only after its NAS said Session-Context-Not-Found to a
 * Disconnect, or did not answer; confirmed with the password; in the audit log and in Ended sessions.
 */
@QuarkusTest
@TestProfile(SessionClosePagesTest.WithSessions.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class SessionClosePagesTest {

    static final String SCHEMA = "session_close_it";
    static final String ACK = "00000000-0000-0000-0000-000000000001";
    static final String GONE = "00000000-0000-0000-0000-000000000002"; // the NAS answers 503
    static final String SILENT = "00000000-0000-0000-0000-000000000003"; // the NAS does not answer
    static final String OTHER = "00000000-0000-0000-0000-000000000004"; // a NAK for another reason

    public static class WithSessions implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String url = System.getenv("CONSOLE_TEST_DB_URL");
            String user = System.getenv("CONSOLE_TEST_DB_USER");
            String password = System.getenv("CONSOLE_TEST_DB_PASSWORD");
            if (url == null || url.isBlank()) {
                return Map.of(); // read while tests are found, even when this test is switched off
            }
            StringBuilder rows = new StringBuilder();
            for (String key : new String[] {ACK, GONE, SILENT, OTHER}) {
                rows.append(rows.isEmpty() ? "" : ",").append("('").append(key).append("', 7, 's-")
                        .append(key.charAt(key.length() - 1)).append("', 'u").append(key.charAt(key.length() - 1))
                        .append("', null, null, null, 10, 20, now() - interval '1 hour', now(), null, 'default')");
            }
            try (Connection c = DriverManager.getConnection(url, user, password);
                    Statement s = c.createStatement()) {
                s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA + "; SET search_path TO "
                        + SCHEMA + ";"
                        + " CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL,"
                        + " acct_session_id text, user_name text, calling_station_id text, framed_ip inet, nas_ip inet,"
                        + " state smallint NOT NULL DEFAULT 0, close_cause smallint NOT NULL DEFAULT 0, terminate_cause"
                        + " integer, status_type smallint NOT NULL DEFAULT 1, session_seconds bigint, input_octets bigint"
                        + " NOT NULL, output_octets bigint NOT NULL, started_at timestamptz, last_received_at timestamptz"
                        + " NOT NULL, stopped_at timestamptz, quality_flags integer NOT NULL DEFAULT 0,"
                        + " projection_version bigint NOT NULL DEFAULT 1, nas_device text, acct_multi_session_id text,"
                        + " virtual_server text DEFAULT 'default');"
                        + " INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name,"
                        + " calling_station_id, framed_ip, nas_ip, input_octets, output_octets, started_at,"
                        + " last_received_at, stopped_at, virtual_server) VALUES " + rows + ";"
                        + " CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT"
                        + " NULL, username text, calling_station_id text, reply text NOT NULL, reason text,"
                        + " virtual_server text NOT NULL DEFAULT 'default', protocol text NOT NULL DEFAULT 'radius',"
                        + " command text, server_id integer, method text, nas_port_type text, store text, groups text,"
                        + " reply_summary text, one_time_code boolean)");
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

    private static String disconnect(String cookie, String key) {
        return TestForms.form().cookie(SessionTokens.COOKIE, cookie).formParam("confirmPassword", "otto").redirects()
                .follow(false).when().post("/sessions/" + key + "/disconnect").then().statusCode(303).extract()
                .header("Location");
    }

    @Test
    void offeredOnlyAfterItsNasSaidItHasNoSuchSessionOrWasSilent() {
        String otto = session("otto");
        assertFalse(get(otto, "/sessions?selected=" + GONE).contains("Close it in radiusward"), "not before a Disconnect");
        assertTrue(given().cookie(SessionTokens.COOKIE, otto).redirects().follow(false).when()
                .get("/sessions/" + GONE + "/close").then().statusCode(303).extract().header("Location")
                .contains("Disconnect+it+first"), "the close page needs the NAS's answer first");

        disconnect(otto, GONE);
        String panel = get(otto, "/sessions?selected=" + GONE);
        assertTrue(panel.contains("Its NAS no longer has this session.") && panel.contains(
                "href=\"/sessions/" + GONE + "/close\">Close it in radiusward…</a>"), panel);
        disconnect(otto, SILENT);
        assertTrue(get(otto, "/sessions?selected=" + SILENT).contains("Close it in radiusward"), "no answer: likewise");
        disconnect(otto, OTHER);
        assertFalse(get(otto, "/sessions?selected=" + OTHER).contains("Close it in radiusward"),
                "a NAK for another reason: the NAS has the session");
        disconnect(otto, ACK);
        assertFalse(get(otto, "/sessions?selected=" + ACK).contains("Close it in radiusward"), "it ended on its NAS");

        String page = get(otto, "/sessions/" + GONE + "/close");
        assertTrue(page.contains("Only if the device is really gone.") && page.contains("Nothing is sent to the NAS."));
        int before = FakeServerApi.COA_CALLS.size();
        String done = TestForms.form().cookie(SessionTokens.COOKIE, otto).redirects().follow(false).when()
                .post("/sessions/" + GONE + "/close").then().statusCode(303).extract().header("Location");
        assertTrue(done.contains("done=Closed+in+radiusward"), done);
        assertTrue(FakeServerApi.COA_CALLS.subList(before, FakeServerApi.COA_CALLS.size()).stream()
                .anyMatch(c -> c.startsWith("POST /coa/close?session-key=" + GONE)), "closed in the cluster, by its key");
        assertEquals(303, given().cookie(SessionTokens.COOKIE, otto).redirects().follow(false).when()
                .get("/sessions/" + GONE + "/close").then().extract().statusCode(), "offered once");
    }

    @Test
    void viewersCannotCloseAndAnOperatorConfirmsWithThePassword() {
        given().cookie(SessionTokens.COOKIE, session("vera")).redirects().follow(false).when()
                .get("/sessions/" + SILENT + "/close").then().statusCode(403);
        String fresh = session("otto");
        disconnect(fresh, SILENT);
        // a fresh step-up from the Disconnect: no password asked again within 5 minutes
        TestForms.form().cookie(SessionTokens.COOKIE, fresh).redirects().follow(false).when()
                .post("/sessions/" + SILENT + "/close").then().statusCode(303)
                .header("Location", containsString("done=Closed+in+radiusward"));
    }

    @Inject
    AuditLog audit;

    private static ValidatableResponse send(String cookie, String path, String password, String... form) {
        // an address of its own each time: three wrong ones from one make it wait
        RequestSpecification f = TestForms.form().header("X-Forwarded-For", "198.51.112." + NEXT.incrementAndGet())
                .cookie(SessionTokens.COOKIE, cookie);
        for (int i = 0; i < form.length; i += 2) {
            f = f.formParam(form[i], form[i + 1]);
        }
        return (password == null ? f : f.formParam("confirmPassword", password)).redirects().follow(false).when().post(path)
                .then();
    }

    private void wrongPasswordFor(String action) {
        String last = audit.recent(1).getFirst().sentence();
        assertTrue(last.startsWith("Wrong password when confirming to " + action + " ("), action + ": " + last);
    }

    /** What a wrong password was for is in the audit log, on every page that changes sessions; nothing is sent. */
    @Test
    void aWrongPasswordSaysWhatItWasFor() {
        String otto = session("otto");
        int sent = FakeServerApi.COA_CALLS.size();
        String asked = send(otto, "/sessions/" + ACK + "/disconnect", null).statusCode(200).extract().asString();
        assertFalse(asked.contains("is not right"), "no password yet: asked for, not refused: " + asked);
        String refused = send(otto, "/sessions/" + ACK + "/disconnect", "wrong").statusCode(200).extract().asString();
        assertTrue(refused.contains("That password or code is not right."), refused);
        wrongPasswordFor("disconnect u1");
        send(otto, "/sessions/" + ACK + "/change", "wrong", "kind", "vlan", "value", "130", "send", "true").statusCode(200);
        wrongPasswordFor("change the session of u1");
        send(otto, "/sessions/" + ACK + "/change", "wrong", "kind", "vlan", "value", "130", "send", "true", "all", "true")
                .statusCode(200);
        wrongPasswordFor("change every session of u1");
        assertEquals(sent, FakeServerApi.COA_CALLS.size(), "nothing reached the servers");

        send(otto, "/sessions/" + GONE + "/disconnect", "otto").statusCode(303); // a right one: the count starts again
        String again = session("otto"); // its confirmation is that session's own
        send(again, "/sessions/" + GONE + "/close", "wrong").statusCode(200);
        wrongPasswordFor("close the session of u2");
        send(again, "/sessions/" + GONE + "/close", "otto").statusCode(303); // closed: offered no more, as other tests expect
    }

    /** Every matching session at once: first what will be sent, then the password, then the run and its result. */
    @Test
    void manySessionsAreDisconnectedAfterTheReviewAndThePassword() {
        String otto = session("otto");
        String nothing = send(otto, "/sessions/bulk", "otto", "action", "disconnect", "send", "true").statusCode(303)
                .extract().header("Location");
        assertTrue(nothing.endsWith("/sessions"), "never without a filter: " + nothing);
        int sent = FakeServerApi.COA_CALLS.size();
        String review = send(otto, "/sessions/bulk", null, "action", "disconnect", "q", "u1").statusCode(200).extract()
                .asString();
        assertTrue(review.contains("<b>1 session</b>"), review);
        send(otto, "/sessions/bulk", "wrong", "action", "disconnect", "q", "u1", "send", "true").statusCode(200)
                .body(containsString("That password or code is not right."));
        wrongPasswordFor("disconnect 1 sessions");
        String asked = send(otto, "/sessions/bulk", null, "action", "disconnect", "q", "u1", "send", "true")
                .statusCode(200).extract().asString();
        assertTrue(asked.contains("Your password, to send it"), asked);
        assertEquals(sent, FakeServerApi.COA_CALLS.size(), "nothing sent before the right password");

        String run = send(otto, "/sessions/bulk", "otto", "action", "disconnect", "q", "u1", "send", "true")
                .statusCode(303).extract().header("Location");
        assertTrue(run.matches(".*/sessions/bulk/[A-Za-z0-9-]+"), run);
        String page = get(otto, run.replaceFirst("^https?://[^/]+", ""));
        assertTrue(page.contains("1"), page);
        for (int i = 0; i < 50 && FakeServerApi.COA_CALLS.size() == sent; i++) {
            java.util.concurrent.locks.LockSupport.parkNanos(100_000_000L);
        }
        assertTrue(FakeServerApi.COA_CALLS.subList(sent, FakeServerApi.COA_CALLS.size()).stream()
                .anyMatch(c -> c.contains(ACK)), "that session, by its key: "
                        + FakeServerApi.COA_CALLS.subList(sent, FakeServerApi.COA_CALLS.size()));
    }

    private static final String ENDED = "00000000-0000-0000-0000-000000000005"; // the servers no longer have it open
    private static final String BUSY = "00000000-0000-0000-0000-00000000000e"; // the servers do not take it

    private static void row(String key, String user) throws Exception {
        sql("INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name, input_octets, output_octets,"
                + " started_at, last_received_at) VALUES ('" + key + "', 7, 's-x', '" + user + "', 1, 1, now(), now())");
    }

    private static void sql(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL") + "?currentSchema=" + SCHEMA,
                System.getenv("CONSOLE_TEST_DB_USER"), System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static String picked(String cookie, String path, String password, java.util.List<String> keys, String... form) {
        RequestSpecification f = TestForms.form().header("X-Forwarded-For", "198.51.113." + NEXT.incrementAndGet())
                .cookie(SessionTokens.COOKIE, cookie).formParam("key", keys.toArray()).formParam("back", "q=s-&page=1");
        for (int i = 0; i < form.length; i += 2) {
            f = f.formParam(form[i], form[i + 1]);
        }
        return (password == null ? f : f.formParam("confirmPassword", password)).when().post("/sessions-selected/" + path)
                .then().statusCode(200).extract().asString();
    }

    /** Sessions ticked in the list: each NAS's answer on the page, an audit entry each, and Close where one is lost. */
    @Test
    void tickedSessionsAreDisconnectedEachWithItsOwnAnswer() throws Exception {
        row(ENDED, "ivy");
        try {
            String otto = session("otto");
            String list = get(otto, "/sessions?q=s-");
            assertTrue(list.contains("name=\"key\" value=\"" + ACK + "\"") && list.contains("name=\"back\" value=\"q=s-\""), list);
            java.util.List<String> all = java.util.List.of(ACK, GONE, SILENT, OTHER, ENDED,
                    "00000000-0000-0000-0000-0000000000ff", "no-key");
            int sent = FakeServerApi.COA_CALLS.size();
            String asked = picked(otto, "disconnect", null, all);
            assertTrue(asked.contains(">Disconnect 5 sessions</button>") && asked.contains(
                    "2 of those selected have ended meanwhile and are left out.") && asked.contains("asked again for 5 minutes"), asked);
            assertTrue(picked(otto, "disconnect/run", "wrong", all).contains("That password or code is not right."));
            wrongPasswordFor("disconnect 5 sessions");
            assertEquals(sent, FakeServerApi.COA_CALLS.size(), "nothing sent before the right password");

            String result = picked(otto, "disconnect/run", "otto", all);
            assertTrue(result.contains("<b>1</b> disconnected · 1 ended already · <b>3 not disconnected</b>"), result);
            assertTrue(result.contains("Disconnect-ACK from hotel") && result.contains("Error-Cause 503")
                    && result.contains("no answer from hotel") && result.contains("Error-Cause 404"), result);
            assertTrue(result.contains("/sessions/" + GONE + "/close") && result.contains("/sessions/" + SILENT + "/close")
                    && !result.contains("/sessions/" + OTHER + "/close") && !result.contains("/sessions/" + ACK + "/close"), result);
            assertTrue(result.contains("href=\"/sessions?q=s-&amp;page=1\""), "back to the list as it was: " + result);
            assertEquals(5, FakeServerApi.COA_CALLS.size() - sent, "each once");
            java.util.List<String> said = audit.recent(6).stream().map(AuditEntry::sentence).toList();
            assertEquals(1, said.stream().filter(e -> e.startsWith("Disconnected session s-1 of u1")).count(), said.toString());
            assertEquals(4, said.stream().filter(e -> e.startsWith("Not disconnected: session s-")).count(), said.toString());
            assertTrue(get(otto, "/sessions?selected=" + GONE).contains("Close it in radiusward"), "offered there too");
            for (String key : new String[] {GONE, SILENT}) { // offered no more, as other tests expect
                send(otto, "/sessions/" + key + "/close", null).statusCode(303);
            }
        } finally {
            sql("DELETE FROM accounting_session WHERE session_key = '" + ENDED + "'");
        }
    }

    @Test
    void tickedSessionsAreChangedAfterTheReviewAndAWrongAttributeIsRefusedByTheReview() {
        String otto = session("otto");
        java.util.List<String> two = java.util.List.of(ACK, OTHER);
        String form = picked(otto, "change", null, two);
        assertTrue(form.contains("Show what will be sent") && form.contains("only when every selected session's NAS is Cisco")
                && !form.contains("Choose what to change"), form);
        assertTrue(picked(otto, "change", null, two, "kind", "vlan", "vlan", "9999").contains("A VLAN number from 1 to 4094"));
        String review = picked(otto, "change", null, two, "kind", "vlan", "vlan", "130");
        assertTrue(review.contains("Will be sent to each as") && review.contains(">Send CoA to 2 sessions</button>"), review);
        String back = picked(otto, "change/run", null, two, "kind", "vlan", "value", "130", "edit", "true");
        assertTrue(back.contains("name=\"vlan\" value=\"130\"") && back.contains("Show what will be sent"), "Back keeps what was typed");
        int bodies = FakeServerApi.COA_BODIES.size();
        String result = picked(otto, "change/run", "otto", two, "kind", "vlan", "value", "130");
        assertTrue(result.contains("<b>1</b> changed · <b>1 not changed</b>") && result.contains("CoA-ACK from hotel"), result);
        assertTrue(FakeServerApi.COA_BODIES.subList(bodies, FakeServerApi.COA_BODIES.size()).stream()
                .allMatch(b -> b.contains("Tunnel-Private-Group-Id = \"130\"")));
        int sent = FakeServerApi.COA_CALLS.size();
        for (String step : new String[] {"change", "change/run"}) { // already by the review
            String refused = picked(otto, step, null, two, "kind", "custom", "custom", "No-Such-Attribute = 1");
            assertTrue(refused.contains("no attribute No-Such-Attribute") && refused.contains("Show what will be sent"), refused);
        }
        assertTrue(picked(otto, "change", null, two, "kind", "custom", "custom", "Unanswered = 1").contains("Send CoA to 2 sessions"),
                "servers that do not answer the check refuse nothing: sending says so");
        for (String path : new String[] {"/sessions/" + ACK + "/change", "/sessions/bulk"}) {
            String refused = send(otto, path, null, "action", "change", "q", "u1", "kind", "custom", "custom",
                    "No-Such-Attribute = 1").statusCode(200).extract().asString();
            assertTrue(refused.contains("no attribute No-Such-Attribute") && refused.contains("Show what will be sent"), refused);
        }
        assertTrue(FakeServerApi.COA_CALLS.subList(sent, FakeServerApi.COA_CALLS.size()).stream()
                .allMatch(c -> c.endsWith("session-key=00000000-0000-0000-0000-000000000000")), "checked, sent to no session");
    }

    @Test
    void whatTheServersDoNotTakeIsNotTriedForEveryTickedSession() throws Exception {
        row(BUSY, "bea"); // the newest: sent first
        try {
            int sent = FakeServerApi.COA_CALLS.size();
            String result = picked(session("otto"), "disconnect/run", "otto", java.util.List.of(ACK, OTHER, BUSY));
            assertTrue(result.contains("<b>0</b> disconnected · <b>3 not disconnected</b>") && result.contains("answered 503: busy")
                    && result.contains("Not tried: the RADIUS servers did not take the one before."), result);
            assertEquals(1, FakeServerApi.COA_CALLS.size() - sent);
        } finally {
            sql("DELETE FROM accounting_session WHERE session_key = '" + BUSY + "'");
        }
    }

    @Test
    void nothingIsSentWithoutATickOrAnOpenSessionOrByAViewer() {
        String otto = session("otto");
        assertTrue(picked(otto, "disconnect", null, java.util.List.of()).contains("No session is selected."));
        assertTrue(picked(otto, "disconnect/run", "otto", java.util.List.of("00000000-0000-0000-0000-0000000000ff"))
                .contains("The selected sessions have ended"));
        String vera = session("vera");
        assertFalse(get(vera, "/sessions").contains("data-picks"), "a viewer ticks nothing");
        TestForms.form().cookie(SessionTokens.COOKIE, vera).formParam("key", ACK).when().post("/sessions-selected/disconnect/run")
                .then().statusCode(403);
    }

    @Test
    void endedSessionsSayAnOperatorClosedIt() {
        EndedSessions.Ended e = new EndedSessions.Ended("k", "u", null, null, "ap", null, "default", null,
                java.time.Instant.now(), 60L, 0, 0, VirtualServerAccounting.OPERATOR, null);
        assertEquals("Closed by an operator", e.howText());
        assertEquals("its NAS no longer had it", e.howDetail());
        assertEquals("operator", new EndedSessions.EndedFilter("", "operator", "", "", "today", 0).how());
        java.time.Instant start = java.time.Instant.now().minusSeconds(4 * 3600);
        EndedSessions.Ended late = new EndedSessions.Ended("k", "u", null, null, "ap", null, "default", start,
                start.plusSeconds(6 * 3600), 3600L, 0, 0, 0, null);
        assertEquals(start.plusSeconds(3600), late.endedAt(),
                "its NAS's end (start and session time), not when a delayed Stop was stored");
    }

    /** The Active sessions review: what its bugs were, as they work now. */
    @Test
    void changeAllStartsWithItsFormABadRangeIsSaidInWordsAndBackKeepsTheVlan() {
        String otto = session("otto");
        String bulk = get(otto, "/sessions/bulk?q=u1&action=change");
        assertTrue(bulk.contains("Show what will be sent") && !bulk.contains("Will be sent to each as"),
                "Change all… asks what to change first: " + bulk);
        assertTrue(bulk.contains("<div class=\"vs-choices\" role=\"radiogroup\""), "radios beside their labels");
        String disconnectAll = get(otto, "/sessions/bulk?q=u1&action=disconnect");
        assertTrue(disconnectAll.contains("<b>1 session</b>") && disconnectAll.contains("Disconnect 1</button>"),
                "nothing to choose: its confirmation at once, in the singular");

        String bad = get(otto, "/sessions?q=10.20.64.0/33");
        assertTrue(bad.contains("10.20.64.0/33 is not an address range") && !bad.contains("invalid input syntax"), bad);

        String preview = TestForms.form().cookie(SessionTokens.COOKIE, otto).formParam("kind", "vlan")
                .formParam("vlan", "130").when().post("/sessions/" + ACK + "/change").then().statusCode(200).extract()
                .asString();
        assertTrue(preview.contains("Will be sent as") && preview.contains("name=\"edit\""), preview);
        String backAgain = TestForms.form().cookie(SessionTokens.COOKIE, otto).formParam("kind", "vlan")
                .formParam("value", "130").formParam("send", "true").formParam("edit", "true").when()
                .post("/sessions/" + ACK + "/change").then().statusCode(200).extract().asString();
        assertTrue(backAgain.contains("name=\"vlan\" value=\"130\"") && backAgain.contains("Show what will be sent"),
                "Back keeps the VLAN typed, and sends nothing");
        assertTrue(backAgain.contains("<label class=\"inline\"><input type=\"checkbox\" name=\"all\""),
                "the tick box beside its words");

        String sorted = get(otto, "/sessions?sort=traffic");
        assertTrue(sorted.contains("the most traffic first · <a href=\"/sessions\">newest first</a>"), sorted);
        String page = get(otto, "/sessions");
        assertTrue(page.contains("<th>User</th><th class=\"col-where\">Where</th><th class=\"col-ip\">IP address</th>"),
                "the shared columns, the place folding under the user while a session is open: " + page);
        assertTrue(page.contains("4 sessions. Tick some, or filter the list, to change or disconnect several at once.")
                && !page.contains("Disconnect all"), "no filter: one quiet line, no buttons, greyed or not");
        String filtered = get(otto, "/sessions?q=u1");
        assertTrue(filtered.contains("<b>1 session matches</b><span class=\"badge accent\">search “u1”</span>")
                && filtered.contains("/sessions/" + ACK + "/change\">Change it…</a>")
                && filtered.contains(">Disconnect it…</a>") && !filtered.contains("Never for every session at once"),
                "one session: its own pages, no \"Change all 1\": " + filtered);
        assertTrue(filtered.contains("Online <a href=\"/sessions\"><b>4</b></a> <span class=\"muted\">(1 match)</span>"),
                "the status line: how many online, how many match: " + filtered);
        String two = get(otto, "/sessions?q=s-");
        assertTrue(two.contains(">Change all 4…</a>") || two.contains(">Change all"), two);
        String none = get(otto, "/sessions?q=nobody");
        assertTrue(none.contains("Filter:<span class=\"badge\">search “nobody”</span>") && !none.contains(
                "No session matches · "), "the bar names the filter; the table alone says none match");
        assertFalse(get(otto, "/sessions?selected=" + ACK).contains(">MAC or caller</th>"),
                "with a panel open the column folds under the user, so Traffic stays in view");
        assertTrue(!page.contains("read-only") && !page.contains("CoA API") && page.contains("Accounting → Ended sessions"),
                "plain words in the introduction and the note");
    }

    @Test
    void aRangeIsOneWhenPostgresTakesIt() {
        assertTrue(new Sessions.Filter("10.20.64.0/20", "", "", "", 0).range());
        assertTrue(new Sessions.Filter("2001:db8::/48", "", "", "", 0).range());
        for (String bad : new String[] {"10.20.64.0/33", "300.1.1.1/8", "2001:db8::/129", "1.2.3.4/999"}) {
            Sessions.Filter f = new Sessions.Filter(bad, "", "", "", 0);
            assertFalse(f.range(), bad);
            assertTrue(f.rangeProblem() != null, bad);
        }
        assertEquals(null, new Sessions.Filter("alice", "", "", "", 0).rangeProblem(), "a plain search: no problem");
    }

    @Test
    void aBulkActionAboveAThousandAsksForTheNumberTyped() {
        assertTrue(SessionsResource.countConfirmed(1000, null), "up to a thousand: not asked");
        assertFalse(SessionsResource.countConfirmed(1001, null));
        assertFalse(SessionsResource.countConfirmed(2104, "2105"), "a typo, or the count changed meanwhile");
        assertTrue(SessionsResource.countConfirmed(2104, " 2104 "));
        assertTrue(SessionsResource.countConfirmed(2104, "2,104"), "as the page writes it");
        String page = get(session("otto"), "/sessions");
        assertTrue(page.contains("list=\"nas-clients\"") && page.contains("<datalist id=\"nas-clients\">"),
                "the NAS client typed, not picked from thousands");
        assertTrue(page.contains("<span class=\"badge ok\">as of ") && page.contains(">Refresh</a>"),
                "a still page that says when it was read");
        assertTrue(page.contains("<div class=\"summary-line\"><span class=\"muted\">SSIDs</span>")
                && page.matches("(?s).*<span class=\"muted\">NAS</span> <a class=\"mono\" href=\"/sessions\\?nas=[^\"]+\">.*"),
                "where they are, in one line, its counts links into the list: " + page);
        assertFalse(get(session("otto"), "/sessions?q=u1").contains("summary-line"), "filtered: the list alone");
        assertTrue(page.contains("counted ") && !page.contains("up to date"), "the summary says when it was counted");
        assertTrue(page.contains("data-suggest=\"/sessions/nas-names\""), "suggestions asked as the admin types");
        assertTrue(page.contains(">Started</a></th><th class=\"num\">") && !page.contains("MAC or caller</th>"),
                "five columns, the MAC folded under the user, so Traffic stays in view");
        String past = get(session("otto"), "/sessions?page=99");
        assertTrue(past.contains("No more sessions on this page: there are 4.") && past.contains(">Newest →</a>")
                && !past.contains("No one is online"), past);
        assertTrue(past.contains("href=\"/sessions\">← Newer</a>"), "Newer jumps to the last page with sessions");
        assertEquals("500,000", io.radiusward.console.Numbers.grouped(500_000L));
        assertEquals("1,152", io.radiusward.console.Numbers.grouped(1152));
        String names = given().cookie(SessionTokens.COOKIE, session("vera")).when().get("/sessions/nas-names?q=OTE")
                .then().statusCode(200).extract().asString();
        assertEquals("[\"hotel\"]", names, "a JSON list, which the page's script reads");
    }

    /** The shared layout (sessions review): quiet sessions, chips, and a bulk action that keeps every filter. */
    @Test
    void quietSessionsChipsAndABulkActionThatKeepsTheFilter() throws Exception {
        String otto = session("otto");
        String page = get(otto, "/sessions");
        assertTrue(page.contains("Quiet over 10 m <a href=\"/sessions?quiet=true\">"), "the quiet count: " + page);
        assertTrue(page.contains(">Wi‑Fi</a>") && page.contains(">Started last hour</a>") && page.contains(">Over 1 GB</a>")
                && page.contains("href=\"/sessions?quiet=true\">Quiet</a>"), "quick chips");
        String quiet = get(otto, "/sessions?quiet=true");
        assertTrue(quiet.contains("chip on\" href=\"/sessions\">Quiet</a>"), "one click off again");
        assertTrue(quiet.contains("<span class=\"badge accent\">quiet over 10 m</span>")
                || quiet.contains("<span class=\"badge\">quiet over 10 m</span>"), "the filter in words: " + quiet);
        assertTrue(get(otto, "/sessions/bulk?quiet=true&big=true&action=disconnect")
                        .contains("No session matches the filter any more"),
                "a bulk action takes every part of the filter: none of the test's sessions is quiet and over 1 GB,"
                        + " so none is reached, never all of them");
        assertTrue(get(otto, "/sessions/bulk?q=s-&action=disconnect").contains("Disconnect"),
                "while a filter that matches gets its confirmation");
        String bulkForm = new String(getClass().getResourceAsStream("/templates/sessions-bulk.html").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(bulkForm.contains("<input type=\"hidden\" name=\"quiet\" value=\"true\">")
                && bulkForm.contains("<input type=\"hidden\" name=\"big\" value=\"true\">"),
                "and the confirmation sends them back with the action");
        String change = get(otto, "/sessions/" + ACK + "/change");
        assertTrue(change.contains("<div class=\"action-layout\">") && change.contains("<dt>Given at login</dt>")
                && change.split(">Cancel</a>", -1).length == 2, "a narrow form, the session beside it, one Cancel");
        String open = get(otto, "/sessions?selected=" + ACK);
        assertTrue(open.contains("Disconnect ends this session only."), "the panel's sentence, plainly");
        assertTrue(page.contains("class=\"col-ip\"") && open.contains("cert-split cert-open")
                && open.contains("<div class=\"muted cert-sub where-under\">"),
                "the place and address fold under the user while a session is open");
        String css = new String(getClass().getResourceAsStream("/META-INF/resources/static/console.css").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(css.indexOf(".place-under { display: none; }") < css.indexOf(".col-place { display: none; }"),
                "the folded place shows on a narrow screen: its hiding rule comes before the one that shows it");
    }

    /** A session with no update for longer than 10 minutes: marked quiet in the list, the panel and the status line. */
    @Test
    void aQuietSessionIsMarkedWhereverItShows() throws Exception {
        String otto = session("otto");
        String key = "00000000-0000-0000-0000-0000000000a9";
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL")
                        + "?currentSchema=" + SCHEMA, System.getenv("CONSOLE_TEST_DB_USER"),
                        System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                java.sql.Statement st = c.createStatement()) {
            st.execute("INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name, input_octets,"
                    + " output_octets, started_at, last_received_at, virtual_server) VALUES ('" + key + "', 1, 'Q1',"
                    + " 'q.uiet', 10, 20, now() - interval '2 hours', now() - interval '25 minutes', 'default')");
            try {
                String page = get(otto, "/sessions");
                assertTrue(page.contains("Quiet over 10 m <a href=\"/sessions?quiet=true\"><span class=\"badge warn\">1</span>"),
                        "the quiet count stands out: " + page);
                assertTrue(page.matches("(?s).*>q\\.uiet</a>.*<span class=\"badge warn\"[^>]*>quiet 2\\d m</span>.*"),
                        "its row marked quiet");
                assertTrue(page.contains("title=\"No update since "), "and since when, on hover");
                String quiet = get(otto, "/sessions?quiet=true");
                assertTrue(quiet.contains(">q.uiet</a>") && !quiet.contains(">u1</a>"), "the Quiet chip lists it alone");
                String open = get(otto, "/sessions?selected=" + key);
                assertTrue(open.matches("(?s).*<h2>q\\.uiet</h2><span class=\"badge warn\"[^>]*>quiet 2\\d m</span>.*")
                        && !open.matches("(?s).*<h2>q\\.uiet</h2><span class=\"badge ok\">.*"),
                        "the panel says quiet, not active: " + open);
            } finally {
                st.execute("DELETE FROM accounting_session WHERE session_key = '" + key + "'");
            }
        }
        assertTrue(get(otto, "/sessions").contains("Quiet over 10 m <a href=\"/sessions?quiet=true\"><b>0</b></a>"),
                "none quiet: plain");
    }
}
