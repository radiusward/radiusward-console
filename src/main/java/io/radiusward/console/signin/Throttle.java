/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Slows down guessing from one address, whatever names it tries: after {@code after} wrong passwords the address waits
 * 1 s before the next try, then twice as long each time, at most a minute. Tries during the wait are refused at once
 * (no thread sleeps). An address is forgotten 15 minutes after its last wrong password or at its first good one.
 * Kept per console process; the lock per operator is shared by every replica.
 */
public final class Throttle {

    static final Duration FORGET = Duration.ofMinutes(15);
    static final Duration MAX_WAIT = Duration.ofMinutes(1);
    static final int MAX_ADDRESSES = 10_000;

    private record State(int failures, Instant last) {}

    private final Map<String, State> addresses = new ConcurrentHashMap<>();
    private final java.util.function.IntSupplier after;

    public Throttle(int after) {
        this(() -> after);
    }

    public Throttle(java.util.function.IntSupplier after) {
        this.after = after;
    }

    /** How long {@code address} still has to wait; zero if it may try now. */
    public Duration waitFor(String address, Instant now) {
        State s = address == null ? null : addresses.get(address);
        if (s == null || s.failures() < after.getAsInt() || !s.last().plus(FORGET).isAfter(now)) {
            return Duration.ZERO;
        }
        int steps = Math.min(s.failures() - after.getAsInt(), 6); // 2^6 s > a minute
        Duration wait = Duration.ofSeconds(1L << steps);
        Instant until = s.last().plus(wait.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : wait);
        return until.isAfter(now) ? Duration.between(now, until) : Duration.ZERO;
    }

    public void failure(String address, Instant now) {
        if (address == null) {
            return;
        }
        addresses.compute(address, (a, s) -> s == null || !s.last().plus(FORGET).isAfter(now)
                ? new State(1, now)
                : new State(s.failures() + 1, now));
        if (addresses.size() > MAX_ADDRESSES) {
            addresses.values().removeIf(s -> !s.last().plus(FORGET).isAfter(now));
        }
    }

    public void success(String address) {
        if (address != null) {
            addresses.remove(address);
        }
    }
}
