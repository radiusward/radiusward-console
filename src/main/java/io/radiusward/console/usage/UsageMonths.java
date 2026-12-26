/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Each user's use per finished UTC month, summed by the console in the background ({@link UsageMonthsJob}) from
 * radiusward's sessions: the Usage page reads a summed month from here and sums the others live.
 */
public interface UsageMonths {

    /** One user's use in one month, or summed over several. */
    record Row(String user, String virtualServer, long sessions, long seconds, long down, long up) {}

    /** The months summed so far, with when. */
    Map<LocalDate, Instant> summed();

    /**
     * The use of the summed months among [{@code from}, {@code to}) per user, added up over them, keeping only
     * {@code virtualServer} when set and users whose name holds {@code nameHolds} (case ignored) when set.
     */
    List<Row> read(LocalDate from, LocalDate to, String virtualServer, String nameHolds);

    /**
     * Stores {@code month}'s use: from then on it is read from here. A month stored before is brought up to date, but no
     * user's use shrinks: with fewer sessions than are stored, radiusward has deleted some since
     * ({@code sessions.retention}), and what is stored stays.
     */
    void store(LocalDate month, List<Row> rows, Instant at);
}
