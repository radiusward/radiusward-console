/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The PostgreSQL store against a real database, in its own schema. Runs when {@code CONSOLE_TEST_DB_URL} (and
 * {@code CONSOLE_TEST_DB_USER}, {@code CONSOLE_TEST_DB_PASSWORD}) name one; skipped otherwise, so the build needs no
 * database.
 */
@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcSessionStoreTest {

    private final Instant t0 = Instant.parse("2026-12-13T10:00:00Z");
    private org.postgresql.ds.PGSimpleDataSource db;
    private SessionStore store;

    @BeforeEach
    void freshSchema() throws Exception {
        db = TestDatabase.migrated("session_test");
        sql("INSERT INTO console_users (name, password_hash, role) VALUES ('ada', 'x', 'admin'), ('otto', 'x', 'operator')");
        store = new JdbcSessionStore(db, Duration.ofMinutes(15), Duration.ofHours(12));
    }

    private void sql(String statement) throws Exception {
        try (Connection c = db.getConnection();
                Statement s = c.createStatement()) {
            s.execute(statement);
        }
    }

    @Test
    void aSessionIsFoundWithItsUsersRoleUntilLogout() {
        store.create("h", "otto", t0, null, null, SessionStore.Stage.FULL);
        assertEquals(Set.of("operator"), store.find("h", t0.plusSeconds(30)).orElseThrow().roles());
        store.delete("h");
        assertTrue(store.find("h", t0.plusSeconds(31)).isEmpty());
    }

    @Test
    void aChangedRoleAppliesAtTheNextRequest() throws Exception {
        store.create("h", "otto", t0, null, null, SessionStore.Stage.FULL);
        sql("UPDATE console_users SET role = 'viewer' WHERE name = 'otto'");
        assertEquals(Set.of("viewer"), store.find("h", t0.plusSeconds(30)).orElseThrow().roles());
    }

    @Test
    void aRemovedOperatorsSessionsGoWithThem() throws Exception {
        store.create("h", "otto", t0, null, null, SessionStore.Stage.FULL);
        sql("DELETE FROM console_users WHERE name = 'otto'");
        assertTrue(store.find("h", t0.plusSeconds(30)).isEmpty());
    }

    @Test
    void useKeepsASessionAliveAndIdleEndsIt() {
        store.create("h", "ada", t0, null, null, SessionStore.Stage.FULL);
        assertTrue(store.find("h", t0.plus(Duration.ofMinutes(10))).isPresent());
        assertTrue(store.find("h", t0.plus(Duration.ofMinutes(20))).isPresent()); // touched at minute 10
        assertTrue(store.find("h", t0.plus(Duration.ofMinutes(40))).isEmpty());
    }

    @Test
    void purgeAndLogOutEverywhere() {
        store.create("a", "ada", t0, "10.8.0.11", "Safari", SessionStore.Stage.FULL);
        store.create("b", "ada", t0.plus(Duration.ofMinutes(20)), "2001:db8::1", null, SessionStore.Stage.FULL);
        store.create("c", "otto", t0.plus(Duration.ofMinutes(20)), null, null, SessionStore.Stage.FULL);
        assertEquals(1, store.purge(t0.plus(Duration.ofMinutes(20))));
        assertEquals(1, store.deleteAllOf("ada"));
        assertTrue(store.find("c", t0.plus(Duration.ofMinutes(21))).isPresent());
    }

    @Test
    void aDisabledOrDeletedOperatorsSessionsEndAtOnce() throws Exception {
        store.create("h", "otto", t0, "10.8.0.14", "Firefox", SessionStore.Stage.FULL);
        sql("UPDATE console_users SET status = 'disabled' WHERE name = 'otto'");
        assertTrue(store.find("h", t0.plusSeconds(30)).isEmpty());
        sql("UPDATE console_users SET status = 'active' WHERE name = 'otto'");
        assertTrue(store.find("h", t0.plusSeconds(31)).isPresent(), "the session row itself was kept");
        sql("UPDATE console_users SET status = 'deleted' WHERE name = 'otto'");
        assertTrue(store.find("h", t0.plusSeconds(32)).isEmpty());
    }

    @Test
    void aHalfFinishedLoginGivesOnlyThePasswordChangeRole() {
        store.create("h", "otto", t0, null, null, SessionStore.Stage.PASSWORD_CHANGE);
        SessionStore.Session s = store.find("h", t0.plusSeconds(1)).orElseThrow();
        assertEquals(SessionStore.Stage.PASSWORD_CHANGE, s.stage());
        assertEquals(Set.of(SessionStore.PASSWORD_CHANGE_ROLE), s.roles());
    }

    @Test
    void everySessionButTheCurrentOneEnds() {
        store.create("keep", "ada", t0, null, null, SessionStore.Stage.FULL);
        store.create("b", "ada", t0, null, null, SessionStore.Stage.FULL);
        store.create("c", "ada", t0, null, null, SessionStore.Stage.FULL);
        store.create("o", "otto", t0, null, null, SessionStore.Stage.FULL);
        assertEquals(2, store.deleteAllExcept("ada", "keep"));
        assertTrue(store.find("keep", t0.plusSeconds(1)).isPresent());
        assertTrue(store.find("o", t0.plusSeconds(1)).isPresent());
    }
}
