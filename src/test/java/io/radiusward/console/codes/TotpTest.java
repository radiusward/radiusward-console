/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class TotpTest {

    /** RFC 6238 Appendix B: the SHA-1 secret and its 8-digit codes. */
    @Test
    void theRfc6238TestVectors() {
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        long[][] vectors = {{59L, 94287082L}, {1111111109L, 7081804L}, {1111111111L, 14050471L}, {1234567890L, 89005924L},
            {2000000000L, 69279037L}, {20000000000L, 65353130L}};
        for (long[] v : vectors) {
            assertEquals(String.format("%08d", v[1]), Totp.code(secret, Totp.step(Instant.ofEpochSecond(v[0])), "HmacSHA1", 8), "T=" + v[0]);
        }
    }

    @Test
    void aCodeWorksOneStepEitherSideAndNeverTwice() {
        byte[] secret = Totp.newSecret();
        Instant now = Instant.parse("2026-12-14T10:00:10Z");
        long step = Totp.step(now);
        assertEquals(step, Totp.verify(secret, Totp.code(secret, step), now, null).getAsLong());
        assertEquals(step - 1, Totp.verify(secret, Totp.code(secret, step - 1), now, null).getAsLong());
        assertEquals(step + 1, Totp.verify(secret, Totp.code(secret, step + 1), now, null).getAsLong());
        assertTrue(Totp.verify(secret, Totp.code(secret, step - 2), now, null).isEmpty(), "too old");
        assertTrue(Totp.verify(secret, Totp.code(secret, step), now, step).isEmpty(), "used already");
        assertTrue(Totp.verify(secret, "12345", now, null).isEmpty());
        assertTrue(Totp.verify(secret, null, now, null).isEmpty());
    }

    @Test
    void base32RoundTripsAndRefusesOtherLetters() {
        byte[] secret = Totp.newSecret();
        String text = Totp.base32(secret);
        assertEquals(32, text.length());
        assertArrayEquals(secret, Totp.fromBase32(text.toLowerCase().replaceAll("(.{4})", "$1 ")));
        assertNull(Totp.fromBase32("not base32!"));
    }

    @Test
    void theQrCodeAddressIsWhatAuthenticatorAppsRead() {
        String uri = Totp.uri("radiusward console", "ada", Totp.fromBase32("JBSWY3DPEHPK3PXP"));
        assertEquals("otpauth://totp/radiusward%20console:ada?secret=JBSWY3DPEHPK3PXP&issuer=radiusward%20console"
                + "&algorithm=SHA1&digits=6&period=30", uri);
    }
}
