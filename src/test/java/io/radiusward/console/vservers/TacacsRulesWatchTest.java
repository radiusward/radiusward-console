/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.audit.MemoryAuditLog;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A change of the TACACS+ rules file, made on the servers, in the audit log. */
class TacacsRulesWatchTest {

    private static final String A = "3f1c2b9e8d7a6f5e4d3c2b1a0f9e8d7c6b5a49382716051f2e3d4c5b6a798011";
    private static final String B = "aa11bb22cc33dd44ee55ff6600112233445566778899aabbccddeeff00112233";

    @Test
    void theFileInUseIsNotedOnceAndEachNewChecksumAsAChange() {
        TacacsRulesWatch watch = new TacacsRulesWatch();
        watch.audit = new MemoryAuditLog();
        Instant now = Instant.parse("2026-12-24T18:00:00Z");
        assertTrue(watch.check(page(A, 16), now), "the first look notes the file in use");
        assertFalse(watch.check(page(A, 16), now.plusSeconds(60)), "the same file: nothing new");
        assertTrue(watch.check(page(B, 17), now.plusSeconds(120)), "a new checksum: a change");
        assertFalse(watch.check(page(B, 17), now.plusSeconds(180)));
        List<String> said = watch.audit.search(new AuditLog.Query(Set.of(AuditEntry.Kind.CHANGE), AuditLog.Query.SYSTEM,
                        "TACACS+", "tacacs.rules", null, null, null, null, null, 10, null))
                .stream().map(s -> s.entry().sentence()).toList();
        assertEquals(List.of("TACACS+ rules file changed on server 1, server 2: 17 rules, checksum aa11bb22cc33 (was"
                + " 3f1c2b9e8d7a)", "TACACS+ rules file in use on server 1, server 2: 16 rules, checksum 3f1c2b9e8d7a"),
                said, "newest first");
        assertFalse(watch.check(new Tacacs.Page(List.of(), null, null, "no answer", now), now), "servers silent");
    }

    private static Tacacs.Page page(String sha, int rules) {
        Instant at = Instant.parse("2026-12-24T17:00:00Z");
        return new Tacacs.Page(List.of(
                        new Tacacs.Server(1, true, false, at, true, "/etc/radiusward/tacacs.rules", rules, sha, at, null, null,
                                40, "n"),
                        new Tacacs.Server(2, false, false, at, true, "/etc/radiusward/tacacs.rules", rules, sha, at, null,
                                null, 40, "n")),
                true, true, null, at);
    }
}
