/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AddressLimitTest {

    @Test
    void anAddressGetsItsLimitPerHourAndAnotherAddressIsCountedApart() {
        AddressLimit limit = new AddressLimit();
        Instant t = Instant.parse("2026-12-14T10:00:00Z");
        for (int i = 0; i < 3; i++) {
            assertTrue(limit.allow("10.0.0.1", 3, t.plusSeconds(i)));
        }
        assertFalse(limit.allow("10.0.0.1", 3, t.plusSeconds(10)));
        assertTrue(limit.allow("10.0.0.2", 3, t.plusSeconds(10)));
        assertTrue(limit.allow("10.0.0.1", 3, t.plus(Duration.ofMinutes(61))), "an hour later the old requests no longer count");
    }
}
