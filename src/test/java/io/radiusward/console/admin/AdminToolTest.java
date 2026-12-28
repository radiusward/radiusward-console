/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.MemoryAuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.MemorySessionStore;
import io.radiusward.console.session.SessionStore;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class AdminToolTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final PasswordHashes hashes = new PasswordHashes(10, 12);
    private final MemoryConsoleUsers users = new MemoryConsoleUsers(Map.of("ada", "admin", "otto", "operator"), hashes);
    private final MemorySessionStore sessions = new MemorySessionStore(Duration.ofMinutes(15), Duration.ofHours(12), users::find);
    private final MemoryAuditLog audit = new MemoryAuditLog();
    private final io.radiusward.console.codes.MemoryOneTimeCodes codes = new io.radiusward.console.codes.MemoryOneTimeCodes();
    private final AdminTool tool = new AdminTool(users, sessions, audit, hashes, Duration.ofDays(7), "host h as root", codes);

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        out.reset();
        err.reset();
        return tool.run(List.of(args), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), t0);
    }

    private String printed() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String temporaryPassword() {
        Matcher m = Pattern.compile("^ {4}(\\S+)$", Pattern.MULTILINE).matcher(printed());
        assertTrue(m.find(), printed());
        return m.group(1);
    }

    private AuditEntry last() {
        return audit.recent(1).getFirst();
    }

    @Test
    void createGivesATemporaryPasswordShownOnceAndRecordsWhoRanIt() {
        assertEquals(0, run("create", "jade", "--role", "viewer", "--full-name", "Jade Okafor"));
        String password = temporaryPassword();
        assertTrue(password.matches("([a-zA-Z2-9]{4}-){3}[a-zA-Z2-9]{4}"), password);
        Account jade = users.find("jade").orElseThrow();
        assertEquals("viewer", jade.role());
        assertEquals("Jade Okafor", jade.fullName());
        assertTrue(jade.passwordTemporary());
        assertEquals(t0.plus(Duration.ofDays(7)), jade.passwordExpiresAt());
        assertTrue(PasswordHashes.matches(password, jade.passwordHash()));
        assertEquals("Added jade to the team (viewer) with the admin tool", last().sentence());
        assertEquals("host h as root", last().details().get("where"));
        assertEquals("system", last().actor());
    }

    @Test
    void createRefusesATakenNameABadNameOrRoleAndExplainsUsage() {
        assertEquals(1, run("create", "otto", "--role", "viewer"));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("taken"));
        assertEquals(1, run("create", "Bad Name", "--role", "viewer"));
        assertEquals(1, run("create", "kim", "--role", "root"));
        assertEquals(2, run("create", "kim"));
        assertEquals(2, run());
        assertEquals(2, run("frobnicate"));
        assertFalse(users.find("kim").isPresent());
    }

    @Test
    void resetPasswordEndsTheSessionsAndTheLock() {
        sessions.create("s1", "otto", t0, null, null, SessionStore.Stage.FULL);
        for (int i = 0; i < 5; i++) {
            users.recordFailure("otto", t0, 5, Duration.ofMinutes(15));
        }
        assertEquals(0, run("reset-password", "otto"));
        String password = temporaryPassword();
        Account otto = users.find("otto").orElseThrow();
        assertTrue(otto.passwordTemporary());
        assertFalse(otto.lockedAt(t0));
        assertTrue(PasswordHashes.matches(password, otto.passwordHash()));
        assertTrue(sessions.find("s1", t0.plusSeconds(1)).isEmpty());
        assertEquals("Reset the password of otto with the admin tool (1 session ended)", last().sentence());
        assertEquals(1, run("reset-password", "nobody"));
    }

    @Test
    void theLastAdminLockedOrDisabledGetsBackIn() {
        for (int i = 0; i < 5; i++) {
            users.recordFailure("ada", t0, 5, Duration.ofMinutes(15));
        }
        users.setStatus("ada", Account.Status.DISABLED);
        assertEquals(0, run("unlock", "ada"));
        assertEquals(0, run("enable", "ada"));
        Account ada = users.find("ada").orElseThrow();
        assertTrue(ada.active());
        assertFalse(ada.lockedAt(t0));
        assertEquals("Enabled ada (was disabled) with the admin tool", last().sentence());
        assertEquals(0, run("enable", "ada"));
        assertTrue(printed().contains("already active"));
    }

    @Test
    void listShowsStatesAndSaysWhenThereIsNoAdmin() {
        users.setStatus("ada", Account.Status.DISABLED);
        run("create", "jade", "--role", "viewer");
        assertEquals(0, run("list"));
        String list = printed();
        assertTrue(list.contains("jade"), list);
        assertTrue(list.contains("temporary password"), list);
        assertTrue(list.contains("disabled"), list);
        assertTrue(list.contains("No active admin"), list);
    }

    @Test
    void resetCodeRemovesTheCodeAndEndsTheSessions() {
        codes.set("otto", new byte[] {1}, "k", 1, t0, java.util.List.of("h1"));
        sessions.create("s1", "otto", t0, null, null, SessionStore.Stage.FULL);
        assertEquals(0, run("reset-code", "otto"));
        assertTrue(codes.find("otto").isEmpty());
        assertEquals(0, codes.recoveryLeft("otto"));
        assertTrue(sessions.find("s1", t0.plusSeconds(1)).isEmpty());
        assertEquals("Reset the one-time code of otto with the admin tool (1 session ended)", last().sentence());
        assertEquals(1, run("reset-code", "otto"), "no code any more");
    }

    @Test
    void theToolSetsAndRemovesEmailAddressesAndListsThem() {
        assertEquals(0, run("create", "mae", "--role", "viewer", "--email", " mae@example.org "));
        assertEquals("mae@example.org", users.email("mae").orElseThrow());
        assertEquals("Added mae to the team (viewer, e-mail mae@example.org) with the admin tool", last().sentence());
        assertEquals(1, run("create", "bad", "--role", "viewer", "--email", "Mae <mae@example.org>"));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("not an e-mail address"));
        assertTrue(users.find("bad").isEmpty(), "nothing made with a bad address");

        assertEquals(0, run("set-email", "otto", "otto@example.org"));
        assertEquals("otto@example.org", users.email("otto").orElseThrow());
        assertEquals("Changed otto: e-mail address otto@example.org with the admin tool", last().sentence());
        assertEquals("none", last().details().get("e-mailBefore"));
        assertEquals("host h as root", last().details().get("where"));
        assertEquals(0, run("set-email", "otto", "otto@example.org"));
        assertTrue(printed().contains("already has"));
        assertEquals(1, run("set-email", "otto", "not-an-address"));
        assertEquals(1, run("set-email", "nobody", "n@example.org"));
        assertEquals(2, run("set-email", "otto"));

        assertEquals(0, run("list"));
        assertTrue(printed().lines().anyMatch(l -> l.startsWith("otto ") && l.contains("otto@example.org")), printed());

        assertEquals(0, run("remove-email", "otto"));
        assertTrue(users.email("otto").isEmpty());
        assertEquals("Changed otto: e-mail address removed with the admin tool", last().sentence());
        assertEquals(0, run("remove-email", "otto"));
        assertTrue(printed().contains("has no e-mail address"));
    }

    @Test
    void wrongUseShowsTheUsageAndChangesNothing() {
        String[][] wrong = {{"create", "kim", "--role"}, {"create", "kim", "lee", "--role", "viewer"}, {"create", "--role", "viewer"},
            {"create", "kim", "--rank", "viewer"}, {"unlock"}, {"unlock", "ada", "otto"}, {"set-email", "ada"}, {"enable"}};
        for (String[] args : wrong) {
            assertEquals(2, run(args), String.join(" ", args));
            assertTrue(err.toString(StandardCharsets.UTF_8).contains("Usage: AdminTool") && printed().isEmpty());
        }
        for (String help : List.of("help", "--help", "-h")) {
            assertEquals(0, run(help));
            assertTrue(printed().contains("Usage: AdminTool"));
        }
        assertEquals(2, users.list().size());
        assertTrue(audit.recent(5).isEmpty(), "nothing was changed: " + audit.recent(5));
    }

    @Test
    void whatIsSoAlreadyIsSaidAndNotRecorded() {
        assertEquals(0, run("enable", "ada"));
        assertEquals("ada is already active.", printed().strip());
        assertEquals(0, run("remove-email", "ada"));
        assertEquals("ada has no e-mail address.", printed().strip());
        users.setEmail("ada", "ada@example.org");
        assertEquals(0, run("set-email", "ada", "ada@example.org"));
        assertEquals("ada already has the e-mail address ada@example.org.", printed().strip());
        assertTrue(audit.recent(5).isEmpty());
        assertEquals(1, run("set-email", "ada", " "));
        assertEquals("Give an address, or use remove-email.", err.toString(StandardCharsets.UTF_8).strip());
        assertEquals(1, run("set-email", "ada", "not-an-address"));
        assertEquals(1, run("create", "kim", "--role", "viewer", "--email", "not-an-address"));
        assertFalse(users.find("kim").isPresent());
    }

    @Test
    void theListNotesLocksAndTemporaryPasswords() {
        Instant now = Instant.now();
        users.setPassword("ada", hashes.hashNew("a-long-enough-one"), true, now.minusSeconds(60), now.minusSeconds(90));
        users.setPassword("otto", hashes.hashNew("a-long-enough-one"), true, now.plusSeconds(3600), now);
        for (int i = 0; i < 5; i++) {
            users.recordFailure("otto", now, 5, Duration.ofMinutes(15));
        }
        assertEquals(0, run("list"));
        String ada = printed().lines().filter(l -> l.startsWith("ada")).findFirst().orElseThrow();
        String otto = printed().lines().filter(l -> l.startsWith("otto")).findFirst().orElseThrow();
        assertTrue(ada.contains("temporary password expired") && ada.contains("never"), ada);
        assertTrue(otto.contains("locked until ") && otto.contains(" · temporary password") && !otto.contains("expired"), otto);
    }

    @Test
    void howLongATemporaryPasswordWorks() {
        assertEquals("7 days", AdminTool.span(Duration.ofDays(7)));
        assertEquals("1 day", AdminTool.span(Duration.ofHours(24)));
        assertEquals("36 hours", AdminTool.span(Duration.ofHours(36)));
        assertEquals("1 hour", AdminTool.span(Duration.ofMinutes(60)));
        assertEquals("30 minutes", AdminTool.span(Duration.ofMinutes(30)));
    }
}
