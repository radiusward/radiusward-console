/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class EmailAddressesTest {

    @Test
    void oneAddressNoDisplayNameNoSecondRecipientNoLineBreak() {
        assertNull(EmailAddresses.problemWith(EmailAddresses.clean("  otto@example.org ")));
        assertEquals("otto@example.org", EmailAddresses.clean("  otto@example.org "));
        assertNull(EmailAddresses.clean("   "), "blank means none");
        assertNull(EmailAddresses.problemWith(null), "none is fine");
        assertNull(EmailAddresses.problemWith("o.reyes+console@mail.example.co.uk"));
        for (String bad : new String[] {"otto", "otto@example", "otto@@example.org", "Otto <otto@example.org>",
                "otto@example.org,eve@example.org", "otto@example.org\nBcc: eve@example.org", "ot to@example.org"}) {
            assertNotNull(EmailAddresses.problemWith(bad), bad);
        }
        assertNotNull(EmailAddresses.problemWith("a".repeat(250) + "@example.org"));
    }
}
