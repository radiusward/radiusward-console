/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Secrets the servers answered once (a new catch-all's, a NAS client's), kept for exactly one look at the page of the
 * browser session that made it (POST, redirect, GET), then gone: never in a URL, a log or the audit log. In this
 * process's memory only, so behind several console replicas the redirect must reach the same one (sticky sessions);
 * after a restart, or later than {@link #KEPT}, the page says the secret is no longer shown.
 */
@ApplicationScoped
public class ShownOnce {

    static final Duration KEPT = Duration.ofMinutes(5);

    private record Kept(java.util.Map<String, String> secrets, Instant until) {}

    private final ConcurrentHashMap<String, Kept> kept = new ConcurrentHashMap<>();

    /** Keeps {@code secrets} by name ({@code secret}, {@code tacacs.key}) for {@code session}'s next look at {@code what}. */
    void keep(String session, String what, java.util.Map<String, String> secrets, Instant now) {
        kept.entrySet().removeIf(e -> e.getValue().until().isBefore(now));
        kept.put(session + "/" + what, new Kept(java.util.Map.copyOf(secrets), now.plus(KEPT)));
    }

    /** The secrets kept for {@code session} and {@code what}, once; empty when there are none. */
    java.util.Map<String, String> take(String session, String what, Instant now) {
        Kept k = kept.remove(session + "/" + what);
        return k == null || k.until().isBefore(now) ? java.util.Map.of() : k.secrets();
    }
}
