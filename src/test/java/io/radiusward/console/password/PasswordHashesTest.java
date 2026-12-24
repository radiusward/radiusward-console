/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.password;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PasswordHashesTest {

    private final PasswordHashes hashes = new PasswordHashes(12, 12);

    @Test
    void aNewHashIsSaltedBcryptAtTheConfiguredCost() {
        String a = hashes.hashNew("correct horse battery");
        String b = hashes.hashNew("correct horse battery");
        assertTrue(a.startsWith("$2a$12$"), a);
        assertEquals(60, a.length());
        assertNotEquals(a, b, "each hash has its own salt");
        assertTrue(PasswordHashes.matches("correct horse battery", a));
        assertTrue(PasswordHashes.matches("correct horse battery", b));
        assertFalse(PasswordHashes.matches("correct horse batterY", a));
    }

    @Test
    void weakerOrForeignHashesAreRedone() {
        String cost10 = new PasswordHashes(10, 8).hashNew("an old password");
        assertTrue(hashes.needsRehash(cost10));
        assertFalse(hashes.needsRehash(hashes.hashNew("a new password!")));
        assertFalse(new PasswordHashes(11, 12).needsRehash(hashes.hashNew("a new password!")), "higher cost is kept");
        assertTrue(hashes.needsRehash("plain text"));
        assertFalse(PasswordHashes.matches("x", "plain text"));
    }

    @Test
    void newPasswordsNeedTwelveCharactersAndAtMostSeventyTwoBytes() {
        assertEquals("a password needs at least 12 characters", hashes.problemWith("elevenchars"));
        assertNull(hashes.problemWith("twelve chars"));
        assertNull(hashes.problemWith("é".repeat(36)), "72 bytes");
        assertEquals(
                "a password may have at most 72 bytes (fewer characters outside ASCII)",
                hashes.problemWith("é".repeat(37)));
        assertThrows(IllegalArgumentException.class, () -> hashes.hashNew("short"));
    }

    @Test
    void aShortPasswordThatAlreadyWorksIsStillUpgraded() {
        assertTrue(PasswordHashes.matches("ada", hashes.rehash("ada")));
        assertThrows(IllegalArgumentException.class, () -> hashes.rehash("x".repeat(73)));
    }

    @Test
    void theCostStaysWithinSaneBounds() {
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashes(9, 12));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashes(17, 12));
        assertThrows(IllegalArgumentException.class, () -> new PasswordHashes(12, 7));
    }
}
