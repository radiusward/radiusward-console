/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import java.time.Instant;
import java.util.Optional;

/** The setup token in this process only (development and tests). */
public final class MemorySetupTokens implements SetupTokens {

    private record Token(String hash, String madeBy, Instant created, Instant expires, Instant used) {}

    private Token token;

    @Override
    public synchronized Optional<Pending> pending(Instant now) {
        return works(now) ? Optional.of(new Pending(token.madeBy(), token.created())) : Optional.empty();
    }

    @Override
    public synchronized void replace(String hash, String madeBy, Instant now, Instant expiresAt) {
        token = new Token(hash, madeBy, now, expiresAt, null);
    }

    @Override
    public synchronized boolean valid(String hash, Instant now) {
        return works(now) && token.hash().equals(hash);
    }

    @Override
    public synchronized boolean use(String hash, Instant now) {
        if (!valid(hash, now)) {
            return false;
        }
        token = new Token(token.hash(), token.madeBy(), token.created(), token.expires(), now);
        return true;
    }

    private boolean works(Instant now) {
        return token != null && token.used() == null && token.expires().isAfter(now);
    }
}
