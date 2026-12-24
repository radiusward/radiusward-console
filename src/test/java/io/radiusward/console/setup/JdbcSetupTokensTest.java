/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcSetupTokensTest {

    @Test
    void oneTokenAtATimeUsableOnceUntilItRunsOut() throws Exception {
        JdbcSetupTokens tokens = new JdbcSetupTokens(TestDatabase.migrated("setup_test"));
        Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
        tokens.replace("h1", "host-a", t0, t0.plus(Duration.ofHours(24)));
        assertEquals(new SetupTokens.Pending("host-a", t0), tokens.pending(t0).orElseThrow());
        tokens.replace("h2", "host-b", t0.plusSeconds(1), t0.plus(Duration.ofHours(24)));
        assertFalse(tokens.valid("h1", t0.plusSeconds(2)), "a new token replaces the old one");
        assertTrue(tokens.valid("h2", t0.plusSeconds(2)));
        assertFalse(tokens.valid("h2", t0.plus(Duration.ofHours(25))));
        assertTrue(tokens.use("h2", t0.plusSeconds(3)));
        assertFalse(tokens.use("h2", t0.plusSeconds(4)), "used once");
        assertTrue(tokens.pending(t0.plusSeconds(5)).isEmpty());
    }
}
