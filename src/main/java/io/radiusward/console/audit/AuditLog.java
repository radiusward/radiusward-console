/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The console's audit log. Entries are only ever added (and purged when old): nothing in the console edits them. */
public interface AuditLog {

    /** An entry as stored, with its id (newer entries have higher ids). */
    record Stored(long id, AuditEntry entry) {}

    /**
     * What to look for; {@code null} or empty fields don't filter.
     *
     * @param who an operator's name, {@link #SYSTEM}, or {@link #FAILED} (no actor: failed sign-ins)
     * @param text found in the sentence, the actor, the object or the address
     * @param beforeId only entries older than this id (paging)
     */
    record Query(Set<AuditEntry.Kind> kinds, String who, String area, String object, String address, String text,
            Instant from, Instant to, Long beforeId, int limit, String vserver) {

        public static final String SYSTEM = "system";
        public static final String FAILED = "-";

        /** Without a virtual server: every entry, whichever it was about. */
        public Query(Set<AuditEntry.Kind> kinds, String who, String area, String object, String address, String text,
                Instant from, Instant to, Long beforeId, int limit) {
            this(kinds, who, area, object, address, text, from, to, beforeId, limit, null);
        }

        /**
         * What to search for {@link #text}: itself, or for a MAC address each way of writing it, since a device is
         * recorded under the name its store keeps.
         */
        java.util.List<String> texts() {
            String t = text.strip();
            if (!t.matches("[0-9A-Fa-f]{12}|([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|([0-9A-Fa-f]{4}\\.){2}[0-9A-Fa-f]{4}")) {
                return java.util.List.of(t);
            }
            String hex = t.replaceAll("[^0-9A-Fa-f]", "");
            String pairs = hex.replaceAll("(..)(?!$)", "$1:");
            return java.util.List.of(hex, pairs, pairs.replace(':', '-'), hex.replaceAll("(....)(?!$)", "$1."));
        }

        public Query withLimit(int n, Long before) {
            return new Query(kinds, who, area, object, address, text, from, to, before, n, vserver);
        }
    }

    void record(AuditEntry entry);

    /** The newest entries first. */
    default List<AuditEntry> recent(int limit) {
        return search(new Query(Set.of(), null, null, null, null, null, null, null, null, limit)).stream()
                .map(Stored::entry)
                .toList();
    }

    /** Matching entries, newest first, at most {@code limit}, older than {@code beforeId} if given. */
    List<Stored> search(Query query);

    /** How many entries match (ignoring paging). */
    long count(Query query);

    /** Like {@link #count(Query)}, but stops at {@code cap}: counting every match of a common word costs time. */
    default long count(Query query, long cap) {
        return Math.min(count(query), cap);
    }

    /** One entry with its details. */
    Optional<Stored> get(long id);

    /** Everyone who appears as an actor (operators, also deleted ones, and {@code system}), by name. */
    List<String> actors();

    /** The areas that appear. */
    List<String> areas();

    /** Removes entries older than {@code cutoff}; returns how many. */
    int purgeBefore(Instant cutoff);

    /** How many entries are older than {@code cutoff}: what {@link #purgeBefore} would remove. */
    long countBefore(Instant cutoff);
}
