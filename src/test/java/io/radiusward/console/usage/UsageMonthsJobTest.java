/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Which months the background job sums, and again. */
class UsageMonthsJobTest {

    private static final LocalDate OCT = LocalDate.of(2026, 10, 1);
    private static final LocalDate NOV = LocalDate.of(2026, 11, 1);
    private static final LocalDate DEC = LocalDate.of(2026, 12, 1);

    @Test
    void aMonthIsSummedOnceFinishedThenAgainDailyWhileRecent() {
        Instant dec2 = Instant.parse("2026-12-02T12:00:00Z");
        assertEquals(List.of(OCT), UsageMonthsJob.due(OCT, Map.of(), dec2),
                "November ended two days ago: not finished yet; October is");
        Instant dec5 = Instant.parse("2026-12-05T12:00:00Z");
        assertEquals(List.of(OCT, NOV), UsageMonthsJob.due(OCT, Map.of(), dec5), "three days on: November too");
        assertEquals(List.of(), UsageMonthsJob.due(OCT, Map.of(OCT, Instant.parse("2026-12-05T06:00:00Z"),
                NOV, Instant.parse("2026-12-05T06:00:00Z")), dec5), "summed this morning: not again today");
        Instant dec7 = Instant.parse("2026-12-07T12:00:00Z");
        assertEquals(List.of(OCT, NOV), UsageMonthsJob.due(OCT, Map.of(OCT, Instant.parse("2026-11-04T00:00:00Z"),
                NOV, Instant.parse("2026-12-05T06:00:00Z")), dec7),
                "both again a day or more later, for late records: October is 36 days past its end");
        Instant dec12 = Instant.parse("2026-12-12T12:00:00Z");
        assertEquals(List.of(NOV), UsageMonthsJob.due(OCT, Map.of(OCT, Instant.parse("2026-11-04T00:00:00Z"),
                NOV, Instant.parse("2026-12-05T06:00:00Z")), dec12), "October done: 41 days past its end, it stays");
        assertEquals(List.of(), UsageMonthsJob.due(DEC, Map.of(), dec7), "the current month: from its sessions");
    }

    @Test
    void theMemoryStoreAddsUpTheMonthsAndFilters() {
        MemoryUsageMonths m = new MemoryUsageMonths();
        m.store(OCT, List.of(new UsageMonths.Row("ann", "default", 2, 60, 100, 10),
                new UsageMonths.Row("bob", "lab", 1, 30, 50, 5)), Instant.now());
        m.store(NOV, List.of(new UsageMonths.Row("ann", "default", 1, 40, 70, 7)), Instant.now());
        assertEquals(List.of(new UsageMonths.Row("ann", "default", 3, 100, 170, 17)),
                m.read(OCT, DEC, "default", "AN"), "both months, one virtual server, a name part");
        assertEquals(1, m.read(NOV, DEC, "", "").size(), "November alone");
    }
}
