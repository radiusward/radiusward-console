/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Password confirmations folded into what they allowed, an entry's values side by side, and what undoes it. */
class AuditRowsTest {

    private static final Instant NOON = Instant.parse("2026-12-20T12:00:00Z");

    private static AuditLog.Stored row(long id, long second, String who, String about, String sentence) {
        boolean confirmation = sentence.startsWith("Confirmed");
        return new AuditLog.Stored(id, new AuditEntry(NOON.plusSeconds(second), who, "192.0.2.1", confirmation
                ? AuditEntry.Kind.SECURITY : AuditEntry.Kind.CHANGE, "Area", "realm", about, null, sentence, Map.of()));
    }

    private static List<Long> ids(AuditResource.Folded f) {
        return f.rows().stream().map(AuditLog.Stored::id).toList();
    }

    @Test
    void aConfirmationIsFoldedIntoTheNextActionOfThatPerson() {
        AuditResource.Folded f = AuditResource.fold(List.of(row(3, 60, "ada", "uni", "Changed uni"),
                row(2, 30, "otto", "hub", "Changed hub"), row(1, 0, "ada", null, "Confirmed the password to change uni")),
                List.of());
        assertEquals(List.of(3L, 2L), ids(f));
        assertEquals(Set.of(3L), f.confirmed(), "not otto's, though it came first");
    }

    @Test
    void itStaysARowWhenItAllowedNothingShown() {
        AuditLog.Stored c = row(1, 0, "ada", null, "Confirmed the password to change uni");
        for (AuditLog.Stored next : List.of(row(2, 121, "ada", "uni", "Changed uni"), row(2, 5, "ada", "hub", "Changed hub"),
                row(2, 5, "otto", "uni", "Changed uni"))) {
            AuditResource.Folded f = AuditResource.fold(List.of(next, c), List.of());
            assertEquals(List.of(2L, 1L), ids(f), next.toString());
            assertEquals(Set.of(), f.confirmed());
        }
        assertEquals(List.of(1L), ids(AuditResource.fold(List.of(c), List.of())));
    }

    @Test
    void onlyTheVeryNextActionIsMarked() {
        AuditResource.Folded f = AuditResource.fold(List.of(row(3, 20, "ada", "uni", "Changed uni"),
                row(2, 10, "ada", "hub", "Changed hub"), row(1, 0, "ada", null, "Confirmed the password to change uni")),
                List.of());
        assertEquals(List.of(3L, 2L, 1L), ids(f), "hub came in between: the confirmation keeps its row");
        f = AuditResource.fold(List.of(row(3, 20, "ada", "uni", "Changed uni"),
                row(2, 10, "ada", null, "Confirmed the password"), row(1, 0, "ada", null, "Confirmed the password")),
                List.of());
        assertEquals(List.of(3L, 1L), ids(f), "one action is allowed by one confirmation");
    }

    @Test
    void confirmationsFetchedBesideTheViewNeverBecomeRows() {
        AuditLog.Stored uni = row(5, 60, "ada", "uni", "Changed uni");
        AuditResource.Folded f = AuditResource.fold(List.of(uni, row(2, 10, "ada", "uni", "Added uni")),
                List.of(row(1, 0, "ada", null, "Confirmed the password to add hub"),
                        row(4, 50, "ada", null, "Confirmed the password to change uni")));
        assertEquals(List.of(5L, 2L), ids(f));
        assertEquals(Set.of(5L), f.confirmed());
    }

    @Test
    void valuesBeforeAndAfterStandSideBySide() {
        Map<String, String> of = new LinkedHashMap<>();
        of.put("note", "x");
        of.put("roleBefore", "viewer");
        of.put("roleAfter", "admin");
        of.put("oddBefore", "y");
        List<AuditResource.Detail> d = AuditResource.details(of);
        assertEquals(new AuditResource.Detail("role", null, "viewer", "admin"), d.getFirst());
        assertEquals(List.of("x", "y"), d.stream().skip(1).map(AuditResource.Detail::value).toList(), "the rest as they are");
    }

    private static AuditEntry change(String object, Map<String, String> details) {
        return new AuditEntry(NOON, "ada", null, AuditEntry.Kind.CHANGE, "Area", "realm", object, null, "Changed", details);
    }

    @Test
    void anEntryIsUndoneOnlyWhenEveryValueIsBack() {
        AuditEntry first = change("uni", Map.of("port", "1 → 2", "host", "a → b"));
        assertTrue(AuditResource.undoes(first, change("uni", Map.of("port", "2 → 1", "host", "b → a"))));
        assertFalse(AuditResource.undoes(first, change("uni", Map.of("port", "2 → 1", "host", "b → c"))));
        assertFalse(AuditResource.undoes(first, change("uni", Map.of("port", "2 → 1", "host", "c → a"))));
        assertFalse(AuditResource.undoes(first, change("uni", Map.of("port", "2 → 1"))), "the host stayed");
        assertFalse(AuditResource.undoes(first, change("hub", Map.of("port", "2 → 1", "host", "b → a"))));
        assertFalse(AuditResource.undoes(first, change("uni", Map.of("port", "1", "host", "a"))), "no values to compare");
        assertFalse(AuditResource.undoes(change("uni", Map.of()), change("uni", Map.of())));
    }
}
