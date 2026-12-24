/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ThrottleTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final Throttle throttle = new Throttle(3);

    @Test
    void theWaitDoublesAndStopsAtAMinute() {
        for (int i = 0; i < 3; i++) {
            throttle.failure("a", t0);
        }
        assertEquals(Duration.ofSeconds(1), throttle.waitFor("a", t0));
        throttle.failure("a", t0);
        assertEquals(Duration.ofSeconds(2), throttle.waitFor("a", t0));
        throttle.failure("a", t0);
        assertEquals(Duration.ofSeconds(4), throttle.waitFor("a", t0));
        for (int i = 0; i < 10; i++) {
            throttle.failure("a", t0);
        }
        assertEquals(Duration.ofMinutes(1), throttle.waitFor("a", t0));
        assertEquals(Duration.ofSeconds(30), throttle.waitFor("a", t0.plusSeconds(30)));
    }

    @Test
    void anAddressIsForgottenAfterAQuarterOfAnHourOrAGoodLogin() {
        for (int i = 0; i < 5; i++) {
            throttle.failure("a", t0);
            throttle.failure("b", t0);
        }
        throttle.failure("a", t0.plus(Duration.ofMinutes(15)));
        assertEquals(Duration.ZERO, throttle.waitFor("a", t0.plus(Duration.ofMinutes(15))), "counting started again at 1");
        throttle.success("b");
        assertEquals(Duration.ZERO, throttle.waitFor("b", t0));
    }

    @Test
    void anUnknownAddressIsNeverThrottled() {
        throttle.failure(null, t0);
        assertEquals(Duration.ZERO, throttle.waitFor(null, t0));
    }
}
