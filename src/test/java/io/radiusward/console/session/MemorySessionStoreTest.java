/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.operator.Account;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MemorySessionStoreTest {

    private final Instant t0 = Instant.parse("2026-12-13T10:00:00Z");
    private final Map<String, Account> operators = new HashMap<>(Map.of(
            "vera", account("vera", "viewer"), "ada", account("ada", "admin"), "otto", account("otto", "operator")));
    private final SessionStore store =
            new MemorySessionStore(Duration.ofMinutes(15), Duration.ofHours(12), n -> Optional.ofNullable(operators.get(n)));

    private static Account account(String name, String role) {
        return Account.of(name, role, "x");
    }

    @Test
    void aSessionInUseLivesUntilItsMaximumAge() {
        store.create("h", "vera", t0, "10.8.0.1", "Firefox", SessionStore.Stage.FULL);
        for (int m = 10; m < 12 * 60; m += 10) {
            assertTrue(store.find("h", t0.plus(Duration.ofMinutes(m))).isPresent(), "minute " + m);
        }
        assertTrue(store.find("h", t0.plus(Duration.ofHours(12))).isEmpty());
    }

    @Test
    void anUnusedSessionEndsAfterTheIdleTimeout() {
        store.create("h", "vera", t0, "10.8.0.1", "Firefox", SessionStore.Stage.FULL);
        assertTrue(store.find("h", t0.plus(Duration.ofMinutes(14))).isPresent());
        assertTrue(store.find("h", t0.plus(Duration.ofMinutes(29))).isEmpty());
    }

    @Test
    void purgeAndLogOutEverywhere() {
        store.create("a", "ada", t0, null, null, SessionStore.Stage.FULL);
        store.create("b", "ada", t0.plus(Duration.ofMinutes(20)), null, null, SessionStore.Stage.FULL);
        store.create("c", "otto", t0.plus(Duration.ofMinutes(20)), null, null, SessionStore.Stage.FULL);
        assertEquals(1, store.purge(t0.plus(Duration.ofMinutes(20))));
        assertEquals(1, store.deleteAllOf("ada"));
        assertEquals(Set.of("operator"), store.find("c", t0.plus(Duration.ofMinutes(21))).orElseThrow().roles());
    }

    @Test
    void aDisabledOperatorsSessionEndsAndAChangedRoleAppliesAtOnce() {
        store.create("h", "otto", t0, null, null, SessionStore.Stage.FULL);
        operators.put("otto", account("otto", "viewer"));
        assertEquals(Set.of("viewer"), store.find("h", t0.plusSeconds(1)).orElseThrow().roles());
        operators.put("otto", new Account("otto", "", "viewer", Account.Status.DISABLED, "x", false, null, 0, null, null, null, null, null, null));
        assertTrue(store.find("h", t0.plusSeconds(2)).isEmpty());
        operators.remove("otto");
        assertTrue(store.find("h", t0.plusSeconds(3)).isEmpty());
    }
}
