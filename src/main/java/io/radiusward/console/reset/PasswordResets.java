/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import java.time.Instant;
import java.util.Optional;

/** Password reset links, by the SHA-256 of their token; the token itself is never stored. */
public interface PasswordResets {

    /**
     * One link.
     *
     * @param newest whether no newer link was made for the same member (only the newest works)
     */
    record Link(String name, Instant createdAt, Instant expiresAt, Instant usedAt, boolean newest) {}

    void issue(String tokenHash, String name, Instant now, Instant expiresAt, String requestedFrom);

    Optional<Link> find(String tokenHash);

    /** Marks the link used; {@code false} if it already was (so two saves at once can't both use it). */
    boolean use(String tokenHash, Instant now);

    /** How many links were made for {@code name} since {@code since}. */
    int countSince(String name, Instant since);

    /** Removes links made before {@code cutoff}; returns how many. */
    int purgeBefore(Instant cutoff);
}
