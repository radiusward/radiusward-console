/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Test login's reasons in plain words. */
class LoginResultTest {

    private static String why(String reason, String... steps) {
        return new VirtualServerWrites.LoginResult("Access-Reject", reason, List.of(steps), null).whyText();
    }

    @Test
    void aCappedSessionIsSaidWithItsEnd() {
        List<String> steps = new VirtualServerWrites.LoginResult("Access-Accept", "", List.of("password matches",
                "Session-Timeout capped to 3600"), null).steps(java.time.LocalDateTime.of(2027, 3, 30, 23, 0)
                        .atZone(Times.zone()).toInstant());
        assertEquals("password matches", steps.getFirst());
        assertEquals("The session would end on 31 Mar 2027 at 00:00: the user's expiry date, allowed hours or usage limit"
                + " ends it (Session-Timeout 3600 seconds)", steps.getLast());
    }

    @Test
    void theServersTermsAreSaidPlainly() {
        assertEquals("The user is disabled or blocked.", why("Auth-Type := Reject"));
        assertEquals("Group guests refuses its members.", why("Auth-Type := Reject in group guests"));
        assertEquals("Outside the allowed hours: Weekdays 08:00 to 18:00.", why("outside Login-Time Wk0800-1800"));
        assertEquals("Outside the allowed hours: Sat all day.", why("outside Login-Time", "outside Login-Time Sa"));
        assertEquals("Outside the allowed hours.", why("outside Login-Time"));
        assertEquals("The user's expiry date has passed.", why("expired: 2026-01-01"));
        assertEquals("The user has as many devices online as allowed.", why("Simultaneous-Use not granted: 1"));
        assertEquals("wrong password", why("wrong password"));
    }
}
