/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.Operators;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The Operators service on PostgreSQL inside Quarkus, with its transactions: a change without its audit entry is
 * rolled back, and two admins removing each other at once leave one (the advisory lock holds until commit).
 */
@QuarkusTest
@TestProfile(OperatorsDatabaseTest.OnPostgres.class)
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class OperatorsDatabaseTest {

    static final String SCHEMA = "operators_it";

    public static class OnPostgres implements QuarkusTestProfile {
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
                s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE; CREATE SCHEMA " + SCHEMA);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return Map.of(
                    "console.store", "jdbc",
                    "quarkus.datasource.active", "true",
                    "quarkus.datasource.jdbc.url", url + "?currentSchema=" + SCHEMA,
                    "quarkus.datasource.username", user,
                    "quarkus.datasource.password", password,
                    "quarkus.flyway.migrate-at-start", "true",
                    "quarkus.flyway.schemas", SCHEMA,
                    "quarkus.flyway.default-schema", SCHEMA);
        }
    }

    @Inject
    Operators operators;

    @Inject
    ConsoleUsers users;

    @Inject
    DataSource db;

    private void sql(String statement) throws Exception {
        try (Connection c = db.getConnection();
                Statement s = c.createStatement()) {
            s.execute(statement);
        }
    }

    private void make(String name, String role) {
        users.create(new NewOperator(name, "", role, "$2a$10$x", false, null, "test"), Instant.now());
    }

    private static Operators.Actor confirmed(String name) {
        return new Operators.Actor(name, "s-" + name, null, Instant.now());
    }

    @Test
    void aChangeWhoseAuditEntryFailsIsRolledBack() throws Exception {
        make("boss", "admin");
        make("victim", "viewer");
        sql("ALTER TABLE console_audit ADD CONSTRAINT refuse_all CHECK (false) NOT VALID");
        try {
            assertThrows(RuntimeException.class, () -> operators.disable(confirmed("boss"), "victim", Instant.now()));
            assertTrue(users.find("victim").orElseThrow().active(), "no change without its audit entry");
        } finally {
            sql("ALTER TABLE console_audit DROP CONSTRAINT refuse_all");
        }
        operators.disable(confirmed("boss"), "victim", Instant.now());
        assertEquals(Account.Status.DISABLED, users.find("victim").orElseThrow().status());
    }

    @Test
    void twoAdminsRemovingEachOtherAtOnceLeaveOne() throws Exception {
        make("admin-a", "admin");
        make("admin-b", "admin");
        sql("UPDATE console_users SET status = 'disabled' WHERE role = 'admin' AND name NOT IN ('admin-a', 'admin-b')");
        Instant now = Instant.now();
        var pool = Executors.newFixedThreadPool(2);
        List<Future<Boolean>> results = pool.invokeAll(List.<Callable<Boolean>>of(
                () -> attempt(() -> operators.disable(confirmed("admin-a"), "admin-b", now)),
                () -> attempt(() -> operators.disable(confirmed("admin-b"), "admin-a", now))));
        pool.shutdown();
        assertEquals(1, (results.get(0).get() ? 1 : 0) + (results.get(1).get() ? 1 : 0));
        assertEquals(1, users.countActiveAdmins());
    }

    private static boolean attempt(Runnable r) {
        try {
            r.run();
            return true;
        } catch (Operators.Refused e) {
            return false;
        }
    }

    @Test
    void addDeleteRestoreAndPurgeOnPostgres() throws Exception {
        make("chief", "admin");
        String password = operators.add(confirmed("chief"), "dora", "Dora D", "operator", Instant.now());
        Account dora = users.find("dora").orElseThrow();
        assertTrue(dora.passwordTemporary());
        assertTrue(dora.neverSetOwnPassword());
        assertEquals("chief", dora.createdBy());
        assertTrue(io.radiusward.console.password.PasswordHashes.matches(password, dora.passwordHash()));
        operators.delete(confirmed("chief"), "dora", Instant.now());
        assertEquals(Account.Status.DELETED, users.find("dora").orElseThrow().status());
        operators.restore(confirmed("chief"), "dora", Instant.now());
        assertTrue(users.find("dora").orElseThrow().active());
        Instant longAgo = Instant.now().minus(java.time.Duration.ofDays(31));
        operators.delete(new Operators.Actor("chief", "s", null, longAgo), "dora", longAgo);
        assertEquals(List.of("dora"), operators.purge(Instant.now()));
        assertTrue(users.find("dora").isEmpty());
    }
}
