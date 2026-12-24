/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class RecoveryCodesTest {

    @Test
    void tenDifferentCodesInAnAlphabetWithoutLookAlikes() {
        List<String> codes = RecoveryCodes.newCodes();
        assertEquals(10, codes.size());
        assertEquals(10, new HashSet<>(codes).size());
        for (String c : codes) {
            assertTrue(c.matches("[a-hj-km-np-z2-9]{5}-[a-hj-km-np-z2-9]{5}"), c);
        }
    }

    @Test
    void typingWithCapitalsSpacesOrWithoutTheDashStillMatches() {
        assertEquals(RecoveryCodes.hash("k7m4q-2xpre"), RecoveryCodes.hash(" K7M4Q 2XPRE "));
        assertEquals(RecoveryCodes.hash("k7m4q-2xpre"), RecoveryCodes.hash("k7m4q2xpre"));
        assertTrue(RecoveryCodes.looksLikeOne("K7M4Q-2XPRE"));
        assertFalse(RecoveryCodes.looksLikeOne("123456"));
    }
}
