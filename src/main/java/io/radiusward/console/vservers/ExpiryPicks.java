/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.quarkus.qute.TemplateExtension;
import java.time.LocalDate;
import java.util.List;

/** The days most often picked for an expiry, next to the date field: {@code {#for p in expiry:picks}}. */
@TemplateExtension(namespace = "expiry")
public class ExpiryPicks {

    public record Pick(String label, String day) {}

    private ExpiryPicks() {}

    static List<Pick> picks() {
        return of(LocalDate.now(Times.zone()));
    }

    private static List<Pick> of(LocalDate today) {
        return List.of(new Pick("+30 days", today.plusDays(30).toString()), new Pick("+90 days", today.plusDays(90).toString()),
                new Pick("End of month", today.withDayOfMonth(today.lengthOfMonth()).toString()));
    }
}
