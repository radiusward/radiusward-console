/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Settings in memory, for development and tests. */
public final class MemorySettingsStore implements SettingsStore {

    private final Map<String, Row> rows = new HashMap<>();
    private long version;

    @Override
    public synchronized Snapshot read() {
        return new Snapshot(version, Map.copyOf(rows));
    }

    @Override
    public synchronized long version() {
        return version;
    }

    @Override
    public synchronized long save(long expectedVersion, Map<String, Row> upserts, Set<String> removals, Instant now) {
        if (expectedVersion != version) {
            throw new Conflict();
        }
        rows.putAll(upserts);
        removals.forEach(rows::remove);
        return ++version;
    }
}
