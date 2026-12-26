/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** The month sums in memory: development and tests ({@code console.store=memory}). */
public final class MemoryUsageMonths implements UsageMonths {

    private final Map<LocalDate, List<Row>> months = new ConcurrentHashMap<>();
    private final Map<LocalDate, Instant> summed = new ConcurrentHashMap<>();

    @Override
    public Map<LocalDate, Instant> summed() {
        return Map.copyOf(new TreeMap<>(summed));
    }

    @Override
    public List<Row> read(LocalDate from, LocalDate to, String virtualServer, String nameHolds) {
        Map<String, Row> out = new LinkedHashMap<>();
        String holds = nameHolds == null ? "" : nameHolds.toLowerCase(Locale.ROOT);
        months.forEach((month, rows) -> {
            if (month.isBefore(from) || !month.isBefore(to)) {
                return;
            }
            for (Row r : rows) {
                if ((virtualServer != null && !virtualServer.isEmpty() && !virtualServer.equals(r.virtualServer()))
                        || (!holds.isEmpty() && !r.user().toLowerCase(Locale.ROOT).contains(holds))) {
                    continue;
                }
                out.merge(r.user() + "\u0000" + r.virtualServer(), r, (a, b) -> new Row(a.user(), a.virtualServer(),
                        a.sessions() + b.sessions(), a.seconds() + b.seconds(), a.down() + b.down(), a.up() + b.up()));
            }
        });
        return new ArrayList<>(out.values());
    }

    @Override
    public void store(LocalDate month, List<Row> rows, Instant at) {
        Map<String, Row> all = new LinkedHashMap<>();
        months.getOrDefault(month, List.of()).forEach(r -> all.put(r.user() + "\u0000" + r.virtualServer(), r));
        rows.forEach(r -> all.merge(r.user() + "\u0000" + r.virtualServer(), r,
                (kept, now) -> now.sessions() >= kept.sessions() ? now : kept));
        months.put(month, List.copyOf(all.values()));
        summed.put(month, at);
    }
}
