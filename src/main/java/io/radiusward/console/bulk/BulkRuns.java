/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.bulk;

import java.util.List;
import java.util.Optional;

/** Where bulk runs are kept: the console's PostgreSQL, so every replica sees them and a restart leaves their counts. */
public interface BulkRuns {

    void save(BulkRun run);

    Optional<BulkRun> find(String id);

    /** The latest runs, newest first. */
    List<BulkRun> recent(int limit);
}
