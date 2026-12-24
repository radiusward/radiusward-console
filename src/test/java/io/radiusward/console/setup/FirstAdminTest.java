/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.audit.MemoryAuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FirstAdminTest {

    private final Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
    private final PasswordHashes hashes = new PasswordHashes(10, 12);
    private final MemoryAuditLog audit = new MemoryAuditLog();
    private final MemorySetupTokens tokens = new MemorySetupTokens();

    @TempDir
    Path dir;

    private SetupConfig config(String name, Path passwordFile) {
        return new SetupConfig() {
            public Path dataDir() {
                return dir;
            }

            public InitialAdmin initialAdmin() {
                return new InitialAdmin() {
                    public Optional<String> name() {
                        return Optional.ofNullable(name);
                    }

                    public Optional<Path> passwordFile() {
                        return Optional.ofNullable(passwordFile);
                    }
                };
            }

            public Setup setup() {
                return () -> Duration.ofHours(24);
            }
        };
    }

    private MemoryConsoleUsers noAdmin() {
        return new MemoryConsoleUsers(Map.of("vera", "viewer"), hashes);
    }

    private String token() throws Exception {
        return Files.readString(dir.resolve(FirstAdmin.TOKEN_FILE)).strip();
    }

    @Test
    void anExistingAdminMeansNothingToDo() {
        MemoryConsoleUsers users = new MemoryConsoleUsers(Map.of("ada", "admin"), hashes);
        FirstAdmin first = new FirstAdmin(users, tokens, audit, hashes, config("root", null), "h1");
        first.start(t0);
        assertFalse(first.setupMode());
        assertFalse(users.find("root").isPresent(), "initial-admin settings are ignored once there is an admin");
        assertFalse(Files.exists(dir.resolve(FirstAdmin.TOKEN_FILE)));
    }

    @Test
    void theInitialAdminComesFromItsPasswordFileAndMustChangeIt() throws Exception {
        Path secret = dir.resolve("secret");
        Files.writeString(secret, "a long initial password\n");
        MemoryConsoleUsers users = noAdmin();
        new FirstAdmin(users, tokens, audit, hashes, config("root", secret), "h1").start(t0);
        Account root = users.find("root").orElseThrow();
        assertEquals("admin", root.role());
        assertTrue(root.passwordTemporary());
        assertTrue(PasswordHashes.matches("a long initial password", root.passwordHash()), "the trailing newline is not part of it");
        assertEquals("Created the first admin root from the initial-admin settings", audit.recent(1).getFirst().sentence());
    }

    @Test
    void aBadInitialAdminSettingStopsTheConsole() throws Exception {
        Path shortOne = dir.resolve("short");
        Files.writeString(shortOne, "short");
        assertThrows(IllegalStateException.class, () -> new FirstAdmin(noAdmin(), tokens, audit, hashes, config("root", null), "h").start(t0));
        assertThrows(IllegalStateException.class, () -> new FirstAdmin(noAdmin(), tokens, audit, hashes, config("Root!", shortOne), "h").start(t0));
        assertThrows(IllegalStateException.class, () -> new FirstAdmin(noAdmin(), tokens, audit, hashes, config("root", shortOne), "h").start(t0));
        assertThrows(IllegalStateException.class,
                () -> new FirstAdmin(noAdmin(), tokens, audit, hashes, config("root", dir.resolve("missing")), "h").start(t0));
    }

    @Test
    void setupModeWritesATokenOnlyTheConsoleCanReadAndItWorksOnce() throws Exception {
        MemoryConsoleUsers users = noAdmin();
        FirstAdmin first = new FirstAdmin(users, tokens, audit, hashes, config(null, null), "h1");
        first.start(t0);
        assertTrue(first.setupMode());
        Path file = dir.resolve(FirstAdmin.TOKEN_FILE);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        String token = token();

        assertEquals(FirstAdmin.Outcome.WRONG_TOKEN, first.setUp("nope", "ada", "", "a long password", "a long password", "10.0.0.1", t0));
        assertEquals("Wrong setup token", audit.recent(1).getFirst().sentence());
        assertEquals(FirstAdmin.Outcome.BAD_NAME, first.setUp(token, "Ada!", "", "a long password", "a long password", null, t0));
        assertEquals(FirstAdmin.Outcome.BAD_PASSWORD, first.setUp(token, "ada", "", "short", "short", null, t0));
        assertEquals(FirstAdmin.Outcome.BAD_PASSWORD, first.setUp(token, "ada", "", "a long password", "another password", null, t0));

        assertEquals(FirstAdmin.Outcome.CREATED,
                first.setUp(" " + token + "\n", "ada", "Ada Lindqvist", "a long password", "a long password", "10.0.0.1", t0));
        Account ada = users.find("ada").orElseThrow();
        assertFalse(ada.passwordTemporary(), "the admin chose it");
        assertEquals("Ada Lindqvist", ada.fullName());
        assertFalse(first.setupMode());
        assertFalse(Files.exists(file), "the token file goes once it was used");
        assertFalse(tokens.valid(io.radiusward.console.session.SessionTokens.hash(token), t0));
        assertEquals("Created the first admin ada from the setup page", audit.recent(1).getFirst().sentence());
    }

    @Test
    void aTokenRunsOutAndARestartMakesANewOne() throws Exception {
        FirstAdmin first = new FirstAdmin(noAdmin(), tokens, audit, hashes, config(null, null), "h1");
        first.start(t0);
        String old = token();
        assertEquals(FirstAdmin.Outcome.WRONG_TOKEN,
                first.setUp(old, "ada", "", "a long password", "a long password", null, t0.plus(Duration.ofHours(25))));
        first.start(t0.plusSeconds(60));
        assertEquals(FirstAdmin.Outcome.WRONG_TOKEN, first.setUp(old, "ada", "", "a long password", "a long password", null, t0.plusSeconds(61)));
        assertEquals(FirstAdmin.Outcome.CREATED, first.setUp(token(), "ada", "", "a long password", "a long password", null, t0.plusSeconds(62)));
    }

    @Test
    void anotherReplicasTokenIsLeftAloneAndAnAdminMadeElsewhereEndsSetup() {
        MemoryConsoleUsers users = noAdmin();
        new FirstAdmin(users, tokens, audit, hashes, config(null, null), "h1").start(t0);
        Path other = dir.resolve("other");
        FirstAdmin second = new FirstAdmin(users, tokens, audit, hashes, new SetupConfigAt(config(null, null), other), "h2");
        second.start(t0);
        assertTrue(second.setupMode());
        assertFalse(Files.exists(other.resolve(FirstAdmin.TOKEN_FILE)), "h2 keeps h1's token instead of replacing it");

        users.create(new io.radiusward.console.operator.NewOperator("ada", "", "admin", "x", false, null, "t"), t0);
        assertFalse(second.setupMode(), "an admin made elsewhere ends setup here too");
    }

    @Test
    void twoFirstAdminsAtOnceNeverBothSucceed() {
        MemoryConsoleUsers users = noAdmin();
        var a = new io.radiusward.console.operator.NewOperator("a1", "", "admin", "x", false, null, "t");
        var b = new io.radiusward.console.operator.NewOperator("a2", "", "admin", "x", false, null, "t");
        assertTrue(users.createFirstAdmin(a, t0));
        assertFalse(users.createFirstAdmin(b, t0));
    }

    /** The same settings with another data directory: a second replica. */
    private record SetupConfigAt(SetupConfig base, Path dir) implements SetupConfig {
        public Path dataDir() {
            return dir;
        }

        public InitialAdmin initialAdmin() {
            return base.initialAdmin();
        }

        public Setup setup() {
            return base.setup();
        }
    }
}
