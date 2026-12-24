/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.MemoryAuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuthenticatorTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final PasswordHashes hashes = new PasswordHashes(10, 8);
    private final MemoryConsoleUsers users = new MemoryConsoleUsers(Map.of("otto", "operator", "vera", "viewer"), hashes);
    private final MemoryAuditLog audit = new MemoryAuditLog();
    private final Authenticator auth = new Authenticator(users, audit, hashes, 5, Duration.ofMinutes(15), new Throttle(3));

    /** Each wrong try from its own address, so the per-address wait stays out of the way. */
    private SignIn wrong(String name, int i, Instant at) {
        return auth.signIn(name, "wrong", "192.0.2." + i, null, at);
    }

    private AuditEntry last() {
        return audit.recent(1).getFirst();
    }

    @Test
    void theRightPasswordSignsInAndIsRecorded() {
        SignIn result = auth.signIn("otto", "otto", "10.8.0.14", "Firefox", t0);
        assertEquals(new SignIn.Success("otto", "operator", io.radiusward.console.session.SessionStore.Stage.FULL), result);
        assertEquals("Logged in", last().sentence());
        assertEquals("otto", last().actor());
        assertEquals(AuditEntry.Kind.SIGN_IN, last().kind());
        assertEquals("10.8.0.14", last().actorAddress());
        assertEquals("Firefox", last().details().get("browser"));
    }

    @Test
    void everyRefusalLooksTheSameAndOnlyTheAuditLogSaysWhy() {
        assertInstanceOf(SignIn.Refused.class, auth.signIn("nobody", "otto", "192.0.2.1", null, t0));
        assertEquals("Login with an unknown name: nobody", last().sentence());
        assertNull(last().actor());
        assertEquals(AuditEntry.Kind.SECURITY, last().kind());

        assertInstanceOf(SignIn.Refused.class, wrong("otto", 2, t0));
        assertEquals("Wrong password for otto (1st try)", last().sentence());

        users.setStatus("vera", Account.Status.DISABLED);
        assertInstanceOf(SignIn.Refused.class, auth.signIn("vera", "vera", "192.0.2.3", null, t0));
        assertEquals("Refused a login of vera: the account is disabled", last().sentence());
    }

    @Test
    void fiveWrongPasswordsLockEvenTheRightOneUntilTheLockRunsOut() {
        for (int i = 1; i <= 4; i++) {
            wrong("otto", i, t0.plusSeconds(i));
        }
        assertEquals("Wrong password for otto (4th try)", last().sentence());
        wrong("otto", 5, t0.plusSeconds(5));
        assertEquals("Wrong password for otto (5th try; locked for 15 min)", last().sentence());

        assertInstanceOf(SignIn.Refused.class, auth.signIn("otto", "otto", "192.0.2.9", null, t0.plusSeconds(60)));
        assertEquals("Refused a login of otto: locked for 15 more min", last().sentence());

        Instant later = t0.plusSeconds(5).plus(Duration.ofMinutes(15));
        assertInstanceOf(SignIn.Success.class, auth.signIn("otto", "otto", "192.0.2.9", null, later));
        assertEquals(0, users.find("otto").orElseThrow().failedLogins());
    }

    @Test
    void aGoodLoginStartsTheCountAgain() {
        wrong("otto", 1, t0);
        wrong("otto", 2, t0);
        auth.signIn("otto", "otto", "192.0.2.3", null, t0);
        wrong("otto", 4, t0);
        assertEquals("Wrong password for otto (1st try)", last().sentence());
    }

    @Test
    void aLockThatRanOutStartsTheCountAgainAtTheNextWrongPassword() {
        for (int i = 1; i <= 5; i++) {
            wrong("otto", i, t0);
        }
        wrong("otto", 6, t0.plus(Duration.ofMinutes(16)));
        assertEquals("Wrong password for otto (1st try)", last().sentence());
        assertNull(users.find("otto").orElseThrow().lockedUntil());
    }

    @Test
    void oneAddressWaitsAfterThreeWrongPasswordsWhateverNamesItTries() {
        String address = "203.0.113.50";
        auth.signIn("otto", "x1", address, null, t0);
        auth.signIn("vera", "x2", address, null, t0);
        auth.signIn("nobody", "x3", address, null, t0);
        int recorded = audit.recent(100).size();
        assertEquals(new SignIn.Wait(Duration.ofSeconds(1)), auth.signIn("otto", "otto", address, null, t0));
        assertEquals(recorded, audit.recent(100).size(), "waits are not recorded");
        assertInstanceOf(SignIn.Success.class, auth.signIn("otto", "otto", address, null, t0.plusSeconds(1)));
        assertInstanceOf(SignIn.Success.class, auth.signIn("vera", "vera", "198.51.100.1", null, t0), "other addresses never waited");
    }

    @Test
    void emptyOrTooLongInputIsRefusedWithoutCounting() {
        assertInstanceOf(SignIn.Refused.class, auth.signIn("otto", "", "192.0.2.1", null, t0));
        assertInstanceOf(SignIn.Refused.class, auth.signIn(" ", "otto", "192.0.2.1", null, t0));
        assertInstanceOf(SignIn.Refused.class, auth.signIn("otto", "otto" + "x".repeat(70), "192.0.2.1", null, t0));
        assertEquals(0, users.find("otto").orElseThrow().failedLogins());
        assertTrue(audit.recent(10).isEmpty());
    }

    @Test
    void anUnknownNameTakesAboutAsLongAsAWrongPassword() {
        // warm up, then compare medians loosely: the unknown name runs bcrypt against a hash of the same cost
        for (int i = 0; i < 3; i++) {
            auth.signIn("nobody", "x", null, null, t0);
            auth.signIn("vera", "x", null, null, t0.plus(Duration.ofHours(i + 1)));
        }
        long unknown = median(() -> auth.signIn("nobody", "x", null, null, t0));
        long wrongPassword = median(() -> {
            users.recordSuccess("vera", t0); // keep vera unlocked
            auth.signIn("vera", "x", null, null, t0);
        });
        double ratio = (double) Math.max(unknown, wrongPassword) / Math.min(unknown, wrongPassword);
        assertTrue(ratio < 2.5, "unknown " + unknown / 1_000_000 + " ms, wrong password " + wrongPassword / 1_000_000 + " ms");
    }

    private static long median(Runnable r) {
        long[] t = new long[5];
        for (int i = 0; i < t.length; i++) {
            long start = System.nanoTime();
            r.run();
            t[i] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(t);
        return t[t.length / 2];
    }

    @Test
    void namesAreShownSafelyAndTriesCountedInWords() {
        assertEquals("a?b", Authenticator.shown("a\nb"));
        assertEquals(65, Authenticator.shown("x".repeat(100)).length());
        assertEquals("1st", Authenticator.ordinal(1));
        assertEquals("2nd", Authenticator.ordinal(2));
        assertEquals("3rd", Authenticator.ordinal(3));
        assertEquals("11th", Authenticator.ordinal(11));
        assertEquals("22nd", Authenticator.ordinal(22));
    }

    @Test
    void aTemporaryPasswordLeadsToTheNewPasswordStepUntilItExpires() {
        users.setPassword("vera", hashes.rehash("temp-pass-1234"), true, t0.plus(Duration.ofDays(7)), t0);
        assertEquals(new SignIn.Success("vera", "viewer", io.radiusward.console.session.SessionStore.Stage.PASSWORD_CHANGE), auth.signIn("vera", "temp-pass-1234", "192.0.2.1", null, t0));
        assertEquals("Logged in with a temporary password", last().sentence());
        assertInstanceOf(SignIn.Refused.class, auth.signIn("vera", "temp-pass-1234", "192.0.2.1", null, t0.plus(Duration.ofDays(8))));
        assertEquals("Refused a login of vera: the temporary password has expired", last().sentence());
    }
}
