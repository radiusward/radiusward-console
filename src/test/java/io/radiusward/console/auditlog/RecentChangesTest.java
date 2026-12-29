/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.radiusward.console.MacText;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.MemoryAuditLog;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The Overview's last changes: what counts as one, and what somebody did to many objects as one line. */
class RecentChangesTest {

    private final MemoryAuditLog audit = new MemoryAuditLog();
    private Instant at = Instant.parse("2026-12-28T10:00:00Z");

    private void add(String who, AuditEntry.Kind kind, String type, String id, String sentence) {
        audit.record(new AuditEntry(at, who, null, kind, "Users", type, id, null, sentence, Map.of()));
        at = at.plusMillis(20);
    }

    private void devices(String verb, int n) {
        for (int i = 0; i < n; i++) {
            String mac = String.format("02abcd04%04x", i);
            add("ada", AuditEntry.Kind.CHANGE, "device", mac, verb + " device " + mac + " of store staff");
        }
    }

    private List<String> read(String who) {
        return RecentChanges.read(audit, who, 5).stream().map(RecentChanges.Change::sentence).toList();
    }

    @Test
    void loginsConfirmationsTestsAndExportsAreNoChanges() {
        add("ada", AuditEntry.Kind.CHANGE, "group", "staff", "Changed group staff");
        add("ada", AuditEntry.Kind.SIGN_IN, "operator", "ada", "Logged in");
        add("ada", AuditEntry.Kind.SECURITY, "operator", "ada", "Confirmed the password to delete 2 devices");
        add("ada", AuditEntry.Kind.SECURITY, "operator", "ada", "Wrong password when confirming to delete 2 devices");
        add("ada", AuditEntry.Kind.ACTION, "virtual server", "default", "Tested a login of x: Access-Accept");
        add("ada", AuditEntry.Kind.ACTION, null, null, "Exported 64 audit entries as CSV");
        assertEquals(List.of("Changed group staff"), read(null));
    }

    @Test
    void aBulkActionIsOneLine() {
        devices("Deleted", 12);
        add("otto", AuditEntry.Kind.DELETE, "device", "02abcd050000", "Deleted device 02abcd050000 of store staff");
        assertEquals(List.of("Deleted device 02:ab:cd:05:00:00 of store staff", "Deleted 12 devices"), read(null));
        assertEquals(List.of("Deleted 12 devices"), read("ada"));
    }

    @Test
    void aLineOpensItsOwnEntries() {
        devices("Added", 3);
        at = at.plusSeconds(70);
        add("ada", AuditEntry.Kind.DELETE, "device", "02abcd040001", "Deleted device 02abcd040001 of store staff");
        at = at.plusSeconds(50);
        add("ada", AuditEntry.Kind.DELETE, "device", "02abcd040002", "Deleted device 02abcd040002 of store staff");
        RecentChanges.Change bulk = RecentChanges.read(audit, null, 5).getFirst();
        assertEquals("Deleted 2 devices", bulk.sentence());
        assertEquals("/audit?who=ada&kind=deletes&period=range&from=2026-12-28T11:01&to=2026-12-28T11:02",
                bulk.link(java.time.ZoneId.of("Europe/Berlin")));
    }

    @Test
    void whatIsApartInTimeOrInKindStaysApart() {
        devices("Deleted", 2);
        at = at.plusSeconds(61);
        devices("Deleted", 3);
        devices("Blocked", 2);
        assertEquals(List.of("Blocked 2 devices", "Deleted 3 devices", "Deleted 2 devices"), read(null));
    }

    @Test
    void oneObjectChangedTwiceIsNotTwoObjects() {
        add("ada", AuditEntry.Kind.CHANGE, "NAS client", "sw", "Changed NAS client sw: vendor cisco");
        add("ada", AuditEntry.Kind.CHANGE, "NAS client", "sw", "Changed NAS client sw: vendor juniper");
        assertEquals(List.of("Changed NAS client sw: vendor juniper"), read(null));
    }

    @Test
    void anImportSaysItOnce() {
        add("ada", AuditEntry.Kind.CHANGE, "group", "staff", "Added group staff");
        at = at.plusSeconds(90);
        devices("Added", 60);
        add("ada", AuditEntry.Kind.CHANGE, "import", "staff", "Imported 60 devices into store staff");
        assertEquals(List.of("Imported 60 devices into store staff", "Added group staff"), read(null));
    }

    @Test
    void aVeryLongBulkActionIsReadInPagesAndNotForEver() {
        devices("Deleted", 450);
        assertEquals(List.of("Deleted 450 devices"), read(null));
        devices("Blocked", RecentChanges.READ + 5);
        assertEquals(List.of("Blocked at least " + RecentChanges.READ + " devices"), read(null));
    }

    @Test
    void onlyTheMacOfADeviceOrUserGetsColons() {
        assertEquals("Blocked device 02:ab:cd:04:00:0c", MacText.shown("Blocked device 02ABCD04000C"));
        String rules = "TACACS+ rules file changed: 4 rules, checksum d8ab74b2182c";
        assertEquals(rules, MacText.shown(rules));
        assertEquals("Added user 02abcd04000cx", MacText.shown("Added user 02abcd04000cx"));
        assertEquals("staff", MacText.name("staff"));
    }
}
