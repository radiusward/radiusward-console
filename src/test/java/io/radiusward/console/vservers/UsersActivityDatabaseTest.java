/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static io.radiusward.console.TestForms.get;
import static io.radiusward.console.TestForms.session;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.json.JsonObject;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Users → People with an authentication log: last logins, who never logged in, a directory user's two names. */
@QuarkusTest
@TestProfile(UsersActivityDatabaseTest.WithAuthLog.class)
@QuarkusTestResource(value = FakeServerApi.class, restrictToAnnotatedClass = true)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class UsersActivityDatabaseTest {

    static final String SCHEMA = "users_activity_it";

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
                        + SCHEMA + "; CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL,"
                        + " nas text NOT NULL, username text, reply text NOT NULL, reason text, virtual_server text NOT"
                        + " NULL DEFAULT 'default', command text);"
                        + " INSERT INTO auth_log (authdate, nas, username, reply, reason, virtual_server, command) VALUES"
                        + " ('2026-12-01 08:00Z', 'ap-old', 'j.meyer', 'Access-Accept', null, 'default', null),"
                        + " ('2026-12-02 08:00Z', 'ap-new', 'J.Meyer', 'Access-Accept', null, 'harbour', null),"
                        + " ('2026-12-03 08:00Z', 'ap-bad', 'j.meyer', 'Access-Reject', 'wrong password', 'default', null),"
                        + " ('2026-12-04 08:00Z', 'core', 'm.novak', 'Access-Accept', null, 'default', 'show version'),"
                        + " ('2026-12-04 09:00Z', 'ap-x', 'm.novak', 'Access-Accept', null, 'elsewhere', null),"
                        + " ('2026-12-05 08:00Z', 'vpn', 'c.dupont@example.org', 'Access-Accept', null, 'default', null)");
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

    @BeforeEach
    void two() {
        FakeUsers.USERS.clear();
        for (String n : new String[] {"j.meyer", "m.novak"}) {
            FakeUsers.USERS.put(n, new JsonObject().put("name", n).put("groups", "").put("password", "nt")
                    .put("version", 1L));
        }
    }

    @AfterEach
    void off() {
        FakeUsers.USERS.clear();
        FakeUsers.WITH_DIRECTORY.set(false);
    }

    @Test
    void theNewestLoginOfAnySpellingIsShownAndARefusalAfterIt() {
        String vera = session("vera");
        String page = get(vera, "/users");
        assertTrue(page.contains("<td class=\"cert-wrap\">2 Dec 2026 "), page);
        assertTrue(page.contains("refused 3 Dec 2026"), page);
        String panel = get(vera, "/users?selected=j.meyer");
        assertTrue(panel.contains("Last login <span class=\"badge ok\">accepted</span> 2 Dec 2026") && panel.contains(" on ap-new")
                && panel.contains("Since then <span class=\"badge bad\">refused</span> 3 Dec 2026")
                && panel.contains(" on ap-bad: wrong password"), panel);
        assertTrue(get(vera, "/users?selected=m.novak").contains("No login accepted yet"),
                "a command and a login on a server that does not ask this store are none of theirs");
    }

    @Test
    void whoHasNotLoggedInForLongestComesFirst() {
        String vera = session("vera");
        String longest = get(vera, "/users?sort=login");
        assertTrue(longest.indexOf(">m.novak</a>") < longest.indexOf(">j.meyer</a>")
                && longest.contains("sort=login-desc"), longest);
        String newest = get(vera, "/users?sort=login-desc");
        assertTrue(newest.indexOf(">j.meyer</a>") < newest.indexOf(">m.novak</a>"), newest);
    }

    @Test
    void theServersIndexChangesHowLoginsAreReadAndNotWhatIsFound() throws Exception {
        java.util.List<String> names = java.util.List.of("J.Meyer", "j.meyer", "m.novak", "c.dupont@example.org", "nobody");
        java.util.List<String> servers = java.util.List.of("default", "harbour");
        try (Connection c = DriverManager.getConnection(System.getenv("CONSOLE_TEST_DB_URL"),
                System.getenv("CONSOLE_TEST_DB_USER"), System.getenv("CONSOLE_TEST_DB_PASSWORD"));
                Statement s = c.createStatement()) {
            s.execute("SET search_path TO " + SCHEMA);
            c.setAutoCommit(false); // the index goes with the rollback
            LastLogins.Found without = LastLogins.read(c, names, servers);
            assertEquals("ap-new", without.of("j.meyer").nas());
            assertEquals("ap-bad", without.of("j.meyer").refusedNas());
            assertEquals(java.util.Set.of("j.meyer", "c.dupont@example.org"), without.byName().keySet());
            s.execute("CREATE INDEX auth_log_user_login ON auth_log (lower(username), reply, authdate DESC)");
            assertTrue(LastLogins.indexed(c), "as the servers build it (ADR 0058)");
            assertEquals(without, LastLogins.read(c, names, servers));
            c.rollback();
        }
    }

    @Test
    void neverLoggedInIsAFilter() {
        String page = get(session("vera"), "/users?show=never");
        assertTrue(page.contains(">Never logged in 1</a>") && page.contains(">m.novak</a>"), page);
        assertFalse(page.contains(">j.meyer</a>"), page);
        assertEquals(1, page.split("Clear</a>", -1).length - 1);
    }

    @Test
    void aDirectoryUsersLoginUnderTheirPrincipalCounts() {
        FakeUsers.WITH_DIRECTORY.set(true);
        String panel = get(session("vera"), "/users?store=ad&selected=c.dupont");
        assertTrue(panel.contains("accepted</span> 5 Dec 2026") && panel.contains(" on vpn"), panel);
    }
}
