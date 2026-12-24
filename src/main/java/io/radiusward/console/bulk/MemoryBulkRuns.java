/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.bulk;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Bulk runs in memory: development and tests only, lost at restart. */
public final class MemoryBulkRuns implements BulkRuns {

    private final Map<String, BulkRun> runs = new ConcurrentHashMap<>();

    @Override
    public void save(BulkRun run) {
        runs.put(run.id(), run);
    }

    @Override
    public Optional<BulkRun> find(String id) {
        return Optional.ofNullable(runs.get(id));
    }

    @Override
    public List<BulkRun> recent(int limit) {
        return runs.values().stream().sorted(Comparator.comparing(BulkRun::startedAt).reversed()).limit(limit)
                .toList();
    }
}
