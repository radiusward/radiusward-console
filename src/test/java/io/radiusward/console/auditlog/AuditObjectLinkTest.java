/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.radiusward.console.audit.AuditEntry;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** An audit entry's object opens where it lives: a virtual server, a NAS client; nothing once it is deleted. */
class AuditObjectLinkTest {

    private static AuditEntry entry(AuditEntry.Kind kind, String type, String id, String vserver) {
        return new AuditEntry(Instant.now(), "admin", "127.0.0.1", kind, "Virtual servers", type, id, vserver, "x", Map.of());
    }

    @Test
    void virtualServersAndNasClientsAreLinked() {
        assertEquals("/vservers/rv-e2e", AuditResource.objectLink(entry(AuditEntry.Kind.CHANGE, "virtual server", "rv-e2e",
                "rv-e2e")));
        assertEquals("/nas?selected=rv-save-test&vs=rv-e2e", AuditResource.objectLink(entry(AuditEntry.Kind.CHANGE,
                "NAS client", "rv-save-test", "rv-e2e")));
        assertNull(AuditResource.objectLink(entry(AuditEntry.Kind.DELETE, "virtual server", "rv-save-vs", "rv-save-vs")),
                "deleted: nothing to open");
        assertNull(AuditResource.objectLink(entry(AuditEntry.Kind.CHANGE, "setting", "x", null)), "other objects: none");
    }
}
