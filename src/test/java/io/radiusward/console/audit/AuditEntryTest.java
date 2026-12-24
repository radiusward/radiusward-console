/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuditEntryTest {

    private static AuditEntry with(Map<String, String> details) {
        return new AuditEntry(Instant.EPOCH, "ada", null, AuditEntry.Kind.SIGN_IN, "Sign-in", null, null, null, "x", details);
    }

    @Test
    void detailsBecomeAJsonObjectWithEverythingEscaped() {
        assertEquals("{}", with(null).detailsJson());
        Map<String, String> d = new java.util.LinkedHashMap<>();
        d.put("b", "say \"hi\"\\\n");
        d.put("a", "1");
        assertEquals("{\"b\":\"say \\\"hi\\\"\\\\\\u000a\",\"a\":\"1\"}", with(d).detailsJson(), "escaped, in the order written");
    }

    @Test
    void kindsAreStoredAsTheScreenNamesThem() {
        assertEquals("sign-in", AuditEntry.Kind.SIGN_IN.column());
        assertEquals("security", AuditEntry.Kind.SECURITY.column());
    }

    @Test
    void theMemoryLogKeepsTheNewestFirst() {
        MemoryAuditLog log = new MemoryAuditLog();
        for (int i = 0; i < MemoryAuditLog.KEEP + 5; i++) {
            log.record(new AuditEntry(Instant.ofEpochSecond(i), null, null, AuditEntry.Kind.SECURITY, "a", null, null, null, "e" + i, null));
        }
        assertEquals("e" + (MemoryAuditLog.KEEP + 4), log.recent(1).getFirst().sentence());
        assertEquals(MemoryAuditLog.KEEP, log.recent(Integer.MAX_VALUE).size());
    }
}
