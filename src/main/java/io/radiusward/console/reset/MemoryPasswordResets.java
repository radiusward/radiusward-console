/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Reset links in memory, for development and tests. */
public final class MemoryPasswordResets implements PasswordResets {

    private record Row(String name, Instant createdAt, Instant expiresAt, Instant usedAt) {}

    private final Map<String, Row> rows = new ConcurrentHashMap<>();

    @Override
    public void issue(String tokenHash, String name, Instant now, Instant expiresAt, String requestedFrom) {
        rows.put(tokenHash, new Row(name, now, expiresAt, null));
    }

    @Override
    public Optional<Link> find(String tokenHash) {
        Row r = rows.get(tokenHash);
        if (r == null) {
            return Optional.empty();
        }
        boolean newest = rows.values().stream().noneMatch(o -> o.name().equals(r.name()) && o.createdAt().isAfter(r.createdAt()));
        return Optional.of(new Link(r.name(), r.createdAt(), r.expiresAt(), r.usedAt(), newest));
    }

    @Override
    public synchronized boolean use(String tokenHash, Instant now) {
        Row r = rows.get(tokenHash);
        if (r == null || r.usedAt() != null) {
            return false;
        }
        rows.put(tokenHash, new Row(r.name(), r.createdAt(), r.expiresAt(), now));
        return true;
    }

    @Override
    public int countSince(String name, Instant since) {
        return (int) rows.values().stream().filter(r -> r.name().equals(name) && !r.createdAt().isBefore(since)).count();
    }

    @Override
    public int purgeBefore(Instant cutoff) {
        int before = rows.size();
        rows.values().removeIf(r -> r.createdAt().isBefore(cutoff));
        return before - rows.size();
    }
}
