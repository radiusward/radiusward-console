/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * At most {@code max} reset requests an hour from one address, counted in this replica's memory (like the wait after
 * wrong passwords). Bounded: past 10,000 addresses the oldest counts are dropped.
 */
final class AddressLimit {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final int MAX_ADDRESSES = 10_000;

    private final Map<String, Deque<Instant>> seen = new HashMap<>();

    /** Counts a request; {@code false} when the address is over its limit (the request is still counted). */
    synchronized boolean allow(String address, int max, Instant now) {
        String key = address == null ? "" : address;
        if (seen.size() >= MAX_ADDRESSES && !seen.containsKey(key)) {
            seen.values().removeIf(q -> q.isEmpty() || q.peekLast().isBefore(now.minus(WINDOW)));
            if (seen.size() >= MAX_ADDRESSES) {
                seen.clear();
            }
        }
        Deque<Instant> times = seen.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(WINDOW))) {
            times.pollFirst();
        }
        times.addLast(now);
        return times.size() <= max;
    }
}
