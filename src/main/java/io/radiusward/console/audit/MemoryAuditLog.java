/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.audit;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** The audit log in this process only (development and tests): the newest 10,000 entries. */
public final class MemoryAuditLog implements AuditLog {

    static final int KEEP = 10_000;

    private final Deque<Stored> entries = new ArrayDeque<>();
    private long nextId = 1;

    @Override
    public synchronized void record(AuditEntry entry) {
        entries.addFirst(new Stored(nextId++, entry));
        if (entries.size() > KEEP) {
            entries.removeLast();
        }
    }

    @Override
    public synchronized List<Stored> search(Query q) {
        return matching(q).filter(s -> q.beforeId() == null || s.id() < q.beforeId()).limit(q.limit()).toList();
    }

    @Override
    public synchronized long count(Query q) {
        return matching(q).count();
    }

    private Stream<Stored> matching(Query q) {
        List<String> texts = q.text() == null || q.text().isBlank() ? null
                : q.texts().stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();
        return entries.stream().filter(s -> {
            AuditEntry e = s.entry();
            if (q.kinds() != null && !q.kinds().isEmpty() && !q.kinds().contains(e.kind())) {
                return false;
            }
            if (q.who() != null && !q.who().isEmpty()
                    && !(Query.FAILED.equals(q.who()) ? e.actor() == null : q.who().equals(e.actor()))) {
                return false;
            }
            if (q.area() != null && !q.area().isEmpty() && !q.area().equals(e.area())) {
                return false;
            }
            if (q.object() != null && !q.object().isEmpty() && !q.object().equals(e.objectId())) {
                return false;
            }
            if (q.vserver() != null && !q.vserver().isEmpty() && !q.vserver().equals(e.vserver())) {
                return false;
            }
            if (q.address() != null && !q.address().isEmpty() && !q.address().equals(e.actorAddress())) {
                return false;
            }
            if (q.from() != null && e.at().isBefore(q.from()) || q.to() != null && !e.at().isBefore(q.to())) {
                return false;
            }
            return texts == null || Stream.of(e.sentence(), e.actor(), e.objectId(), e.actorAddress())
                    .filter(Objects::nonNull)
                    .anyMatch(v -> texts.stream().anyMatch(v.toLowerCase(Locale.ROOT)::contains));
        });
    }

    @Override
    public synchronized Optional<Stored> get(long id) {
        return entries.stream().filter(s -> s.id() == id).findFirst();
    }

    @Override
    public synchronized List<String> actors() {
        return entries.stream().map(s -> s.entry().actor()).filter(Objects::nonNull).distinct().sorted().toList();
    }

    @Override
    public synchronized List<String> areas() {
        return entries.stream().map(s -> s.entry().area()).filter(Objects::nonNull).distinct().sorted().toList();
    }

    @Override
    public synchronized int purgeBefore(java.time.Instant cutoff) {
        int before = entries.size();
        entries.removeIf(s -> s.entry().at().isBefore(cutoff));
        return before - entries.size();
    }

    @Override
    public synchronized long countBefore(java.time.Instant cutoff) {
        return entries.stream().filter(s -> s.entry().at().isBefore(cutoff)).count();
    }
}
