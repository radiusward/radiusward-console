/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import io.radiusward.console.password.PasswordHashes;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcConsoleUsersTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final PasswordHashes hashes = new PasswordHashes(12, 12);
    private PGSimpleDataSource db;
    private JdbcConsoleUsers users;

    @BeforeEach
    void freshSchema() throws Exception {
        db = TestDatabase.migrated("users_test");
        try (Connection c = db.getConnection();
                PreparedStatement ps = c.prepareStatement("INSERT INTO console_users (name, password_hash, role) VALUES ('ada', ?, 'admin')")) {
            ps.setString(1, new PasswordHashes(10, 8).hashNew("ada's password"));
            ps.executeUpdate();
        }
        users = new JdbcConsoleUsers(db, hashes);
    }

    private String stored() throws Exception {
        try (Connection c = db.getConnection();
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT password_hash FROM console_users WHERE name = 'ada'")) {
            rs.next();
            return rs.getString(1);
        }
    }

    @Test
    void anOperatorIsFoundWithItsState() throws Exception {
        Account a = users.find("ada").orElseThrow();
        assertEquals("admin", a.role());
        assertTrue(a.active());
        assertEquals(0, a.failedLogins());
        assertNull(a.lockedUntil());
        TestDatabase.sql(db, "UPDATE console_users SET status = 'disabled' WHERE name = 'ada'");
        assertEquals(Account.Status.DISABLED, users.find("ada").orElseThrow().status());
        assertTrue(users.find("nobody").isEmpty());
    }

    @Test
    void wrongPasswordsLockAndALockThatRanOutStartsAgain() {
        for (int i = 1; i <= 4; i++) {
            ConsoleUsers.Failures f = users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
            assertEquals(i, f.count());
            assertNull(f.lockedUntil());
        }
        ConsoleUsers.Failures fifth = users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
        assertEquals(t0.plus(Duration.ofMinutes(15)), fifth.lockedUntil());
        assertTrue(users.find("ada").orElseThrow().lockedAt(t0.plusSeconds(60)));

        ConsoleUsers.Failures after = users.recordFailure("ada", t0.plus(Duration.ofMinutes(16)), 5, Duration.ofMinutes(15));
        assertEquals(1, after.count());
        assertNull(after.lockedUntil());
    }

    @Test
    void aGoodLoginClearsTheCountAndTheLock() {
        for (int i = 0; i < 5; i++) {
            users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
        }
        users.recordSuccess("ada", t0.plus(Duration.ofMinutes(20)));
        Account a = users.find("ada").orElseThrow();
        assertEquals(0, a.failedLogins());
        assertNull(a.lockedUntil());
        assertEquals(new ConsoleUsers.Failures(0, null), users.recordFailure("nobody", t0, 5, Duration.ofMinutes(15)));
    }

    @Test
    void aCost10HashBecomesCost12AndStillMatches() throws Exception {
        assertTrue(stored().startsWith("$2a$10$"));
        users.upgradeHash("ada", "ada's password");
        String upgraded = stored();
        assertTrue(upgraded.startsWith("$2a$12$"), upgraded);
        assertTrue(PasswordHashes.matches("ada's password", upgraded));
        users.upgradeHash("ada", "ada's password");
        assertEquals(upgraded, stored(), "a strong enough hash is left alone");
    }

    @Test
    void anUnknownOperatorChangesNothing() throws Exception {
        String before = stored();
        users.upgradeHash("nobody", "whatever");
        assertEquals(before, stored());
    }

    @Test
    void manyAttemptsAtTheFirstAdminAtOnceMakeExactlyOne() throws Exception {
        TestDatabase.sql(db, "UPDATE console_users SET status = 'disabled' WHERE name = 'ada'");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var results = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
        for (int i = 0; i < 8; i++) {
            NewOperator admin = new NewOperator("admin" + i, "", "admin", "x", false, null, "test");
            results.add(pool.submit(() -> users.createFirstAdmin(admin, t0)));
        }
        int made = 0;
        for (var r : results) {
            made += r.get() ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, made);
        assertTrue(users.anyActiveAdmin());
    }

    @Test
    void operatorsAreCreatedListedAndGivenTemporaryPasswords() {
        users.create(new NewOperator("jade", "Jade Okafor", "viewer", "h1", true, t0.plus(Duration.ofDays(7)), "test"), t0);
        Account jade = users.find("jade").orElseThrow();
        assertEquals("Jade Okafor", jade.fullName());
        assertTrue(jade.passwordTemporary());
        assertEquals(t0.plus(Duration.ofDays(7)), jade.passwordExpiresAt());
        assertEquals(java.util.List.of("ada", "jade"), users.list().stream().map(Account::name).toList());

        for (int i = 0; i < 5; i++) {
            users.recordFailure("jade", t0, 5, Duration.ofMinutes(15));
        }
        users.setPassword("jade", "h2", false, null, t0);
        jade = users.find("jade").orElseThrow();
        assertFalse(jade.passwordTemporary());
        assertNull(jade.lockedUntil());
        assertEquals("h2", jade.passwordHash());

        users.setStatus("jade", Account.Status.DISABLED);
        assertEquals(Account.Status.DISABLED, users.find("jade").orElseThrow().status());
        for (int i = 0; i < 5; i++) {
            users.recordFailure("jade", t0, 5, Duration.ofMinutes(15));
        }
        users.unlock("jade");
        assertNull(users.find("jade").orElseThrow().lockedUntil());
        assertThrows(IllegalStateException.class,
                () -> users.create(new NewOperator("jade", "", "viewer", "h", false, null, "t"), t0), "the name is taken");
        assertThrows(IllegalStateException.class,
                () -> users.create(new NewOperator("Bad Name", "", "viewer", "h", false, null, "t"), t0), "the database checks names too");
        assertThrows(IllegalArgumentException.class, () -> users.unlock("nobody"));
    }

    @Test
    void theSignOnSubjectTimeZoneAndMailAreKeptAndCleared() {
        assertTrue(users.ssoSubject("ada").isEmpty() && users.timeZone("ada").isEmpty() && users.email("ada").isEmpty());
        users.setSsoSubject("ada", "f3b1-subject");
        users.setTimeZone("ada", "Europe/Prague");
        users.setEmail("ada", "ada@example.org");
        assertEquals("f3b1-subject", users.ssoSubject("ada").orElseThrow());
        assertEquals("Europe/Prague", users.timeZone("ada").orElseThrow());
        assertEquals("ada@example.org", users.email("ada").orElseThrow());
        users.setTimeZone("ada", null);
        assertTrue(users.timeZone("ada").isEmpty(), "back to the browser's");
        assertTrue(users.ssoSubject("nobody").isEmpty() && users.timeZone("nobody").isEmpty() && users.email("nobody").isEmpty());
    }

    @Test
    void aRightPasswordClearsTheCountButNotALock() {
        for (int i = 0; i < 3; i++) {
            users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
        }
        users.clearFailures("ada");
        assertEquals(0, users.find("ada").orElseThrow().failedLogins());
        assertEquals(1, users.recordFailure("ada", t0, 5, Duration.ofMinutes(15)).count(), "scattered typos do not add up");
        for (int i = 0; i < 4; i++) {
            users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
        }
        users.clearFailures("ada");
        assertTrue(users.find("ada").orElseThrow().lockedAt(t0.plusSeconds(60)), "a lock runs its time");
    }
}
