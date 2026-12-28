/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.Operators;
import io.radiusward.console.reset.PasswordResets;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The nightly jobs as the scheduler runs them: what is past its time goes, the rest stays. */
@QuarkusTest
class PurgeTest {

    @Inject
    Purge purge;

    @Inject
    ConsoleUsers users;

    @Inject
    Operators operators;

    @Inject
    AuditLog audit;

    @Inject
    PasswordResets links;

    private void deleted(String name, Instant at) {
        users.create(new NewOperator(name, "", "viewer", "x", false, null, "ada"), at);
        operators.delete(new Operators.Actor("ada", "x", null, at), name, at);
    }

    @Test
    void operatorsDeletedMoreThanThirtyDaysAgo() {
        Instant now = Instant.now();
        deleted("purge-old", now.minus(Duration.ofDays(31)));
        deleted("purge-new", now.minus(Duration.ofDays(29)));
        purge.purgeDeletedOperators();
        assertFalse(users.find("purge-old").isPresent());
        assertTrue(users.find("purge-new").isPresent(), "can still be restored");
        purge.purgeDeletedOperators();
        assertTrue(users.find("purge-new").isPresent());
    }

    @Test
    void auditEntriesPastTheirTimeAndThePurgeIsRecordedOnce() {
        Instant now = Instant.now();
        purge.purgeOldAuditEntries();
        for (int days : new int[] {401, 399}) {
            audit.record(new AuditEntry(now.minus(Duration.ofDays(days)), "ada", null, AuditEntry.Kind.ACTION, "Operators",
                    "operator", "purge-" + days, null, "Entry of " + days + " days", Map.of()));
        }
        purge.purgeOldAuditEntries();
        assertEquals(0, about("purge-401"));
        assertEquals(1, about("purge-399"));
        long said = purges();
        assertTrue(said >= 1);
        purge.purgeOldAuditEntries();
        assertEquals(said, purges(), "nothing to purge, nothing recorded");
    }

    private int about(String object) {
        return audit.search(new AuditLog.Query(java.util.Set.of(), null, null, object, null, null, null, null, null, 5)).size();
    }

    private long purges() {
        return audit.recent(1000).stream().filter(e -> e.sentence().startsWith("Purged ") && e.sentence().contains("audit entries"))
                .count();
    }

    @Test
    void resetLinksADayOld() {
        Instant now = Instant.now();
        links.issue("purge-hash-old", "otto", now.minus(Duration.ofHours(25)), now.minus(Duration.ofHours(24)), "10.8.0.11");
        links.issue("purge-hash-new", "vera", now.minus(Duration.ofHours(23)), now.minus(Duration.ofHours(22)), "10.8.0.11");
        purge.purgeResetLinks();
        assertTrue(links.find("purge-hash-old").isEmpty());
        assertTrue(links.find("purge-hash-new").isPresent());
    }
}
