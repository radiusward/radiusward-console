/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.radiusward.console.ViewerZone;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Times of the certificates' and realms' pages in the viewer's zone ({@link ViewerZone}), as the audit log shows them;
 * UTC outside a request (tests building rows directly).
 */
final class Times {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ENGLISH);
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DAY_SECONDS =
            DateTimeFormatter.ofPattern("d MMM yyyy HH:mm:ss", Locale.ENGLISH);

    private Times() {}

    /** {@code 19:10:14} in the viewer's zone. */
    static String clock(Instant at) {
        return at.atZone(zone()).format(CLOCK);
    }

    /** {@code 19:10} in the viewer's zone. */
    static String minute(Instant at) {
        return at.atZone(zone()).format(MINUTE);
    }

    /** {@code 20 Dec 2026 16:08} in the viewer's zone. */
    static String dayTime(Instant at) {
        return at.atZone(zone()).format(DAY_TIME);
    }

    /** {@code 20:36:14} today, {@code 22 Dec 2026 20:36:14} on another day: a time never misread as today's. */
    static String clockOrDay(Instant at) {
        ZoneId zone = zone();
        return at.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone)) ? clock(at) : daySeconds(at);
    }

    /** {@code 21 Dec 2026 22:10:27} in the viewer's zone. */
    static String daySeconds(Instant at) {
        return at.atZone(zone()).format(DAY_SECONDS);
    }

    static ZoneId zone() {
        try {
            if (Arc.container() != null && Arc.container().requestContext().isActive()) {
                try (InstanceHandle<ViewerZone> viewer = Arc.container().instance(ViewerZone.class)) {
                    if (viewer.isAvailable()) {
                        return viewer.get().zone();
                    }
                }
            }
        } catch (RuntimeException e) {
            // not in a request: UTC
        }
        return ZoneOffset.UTC;
    }
}
