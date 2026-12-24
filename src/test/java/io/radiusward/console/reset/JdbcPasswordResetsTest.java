/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import io.radiusward.console.operator.JdbcConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcPasswordResetsTest {

    @Test
    void linksAreNewestFirstUsedOnceCountedAndPurgedAndAddressesStored() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("reset_test");
        TestDatabase.sql(db, "INSERT INTO console_users (name, password_hash, role) VALUES ('otto', 'x', 'operator')");
        JdbcConsoleUsers users = new JdbcConsoleUsers(db, new PasswordHashes(10, 12));
        assertTrue(users.email("otto").isEmpty());
        users.setEmail("otto", "otto@example.org");
        assertEquals("otto@example.org", users.email("otto").orElseThrow());
        users.setEmail("otto", null);
        assertTrue(users.email("otto").isEmpty());

        JdbcPasswordResets links = new JdbcPasswordResets(db);
        Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
        links.issue("h1", "otto", t0, t0.plus(Duration.ofMinutes(30)), "10.8.0.14");
        var first = links.find("h1").orElseThrow();
        assertEquals("otto", first.name());
        assertEquals(t0.plus(Duration.ofMinutes(30)), first.expiresAt());
        assertNull(first.usedAt());
        assertTrue(first.newest());

        links.issue("h2", "otto", t0.plusSeconds(60), t0.plus(Duration.ofMinutes(31)), null);
        assertFalse(links.find("h1").orElseThrow().newest(), "a newer link replaces it");
        assertTrue(links.find("h2").orElseThrow().newest());
        assertEquals(2, links.countSince("otto", t0));
        assertEquals(1, links.countSince("otto", t0.plusSeconds(1)));

        assertTrue(links.use("h2", t0.plusSeconds(120)));
        assertFalse(links.use("h2", t0.plusSeconds(121)), "a link is used once");
        assertEquals(t0.plusSeconds(120), links.find("h2").orElseThrow().usedAt());
        assertTrue(links.find("nope").isEmpty());

        assertEquals(1, links.purgeBefore(t0.plusSeconds(30)));
        assertTrue(links.find("h1").isEmpty());
        assertThrows(IllegalStateException.class, () -> links.issue("h3", "nobody", t0, t0, null), "only for a member");
        TestDatabase.sql(db, "DELETE FROM console_users WHERE name = 'otto'");
        assertTrue(links.find("h2").isEmpty(), "a member's links go with the member");
    }
}
