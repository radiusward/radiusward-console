/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcOneTimeCodesTest {

    @Test
    void codesAreSetUsedOnceAndCleared() throws Exception {
        PGSimpleDataSource db = TestDatabase.migrated("codes_test");
        TestDatabase.sql(db, "INSERT INTO console_users (name, password_hash, role) VALUES ('ada', 'x', 'admin'), ('otto', 'x', 'operator')");
        JdbcOneTimeCodes codes = new JdbcOneTimeCodes(db);
        Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
        codes.set("ada", new byte[] {9, 8, 7}, "key1", 100, t0, List.of("h1", "h2"));
        var e = codes.find("ada").orElseThrow();
        assertArrayEquals(new byte[] {9, 8, 7}, e.sealedSecret());
        assertEquals("key1", e.keyId());
        assertEquals(100L, e.lastStep());
        assertEquals(Set.of("ada"), codes.enrolled());
        assertTrue(codes.find("otto").isEmpty());

        assertFalse(codes.useStep("ada", 100), "the setup step was used already");
        assertTrue(codes.useStep("ada", 101));
        assertFalse(codes.useStep("ada", 101), "a code works once");

        assertEquals(2, codes.recoveryLeft("ada"));
        assertTrue(codes.useRecovery("ada", "h1", t0));
        assertFalse(codes.useRecovery("ada", "h1", t0));
        assertFalse(codes.useRecovery("otto", "h2", t0), "someone else's code");
        assertEquals(1, codes.recoveryLeft("ada"));
        codes.replaceRecovery("ada", List.of("n1", "n2", "n3"));
        assertEquals(3, codes.recoveryLeft("ada"));

        codes.clear("ada");
        assertTrue(codes.find("ada").isEmpty());
        assertEquals(0, codes.recoveryLeft("ada"));
    }
}
