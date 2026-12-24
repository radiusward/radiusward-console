/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import java.time.Instant;
import java.util.Optional;

/** The setup token's hash, shared by every replica; at most one valid token at a time. */
public interface SetupTokens {

    /** A token that still works: which host's data directory holds its file. */
    record Pending(String madeBy, Instant createdAt) {}

    Optional<Pending> pending(Instant now);

    /** Replaces every earlier token with this one. */
    void replace(String hash, String madeBy, Instant now, Instant expiresAt);

    /** Whether the token with this hash still works. */
    boolean valid(String hash, Instant now);

    /** Uses the token up; {@code false} if it no longer works. */
    boolean use(String hash, Instant now);
}
