/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.setup;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.OperatorNames;
import io.radiusward.console.operator.TemporaryPasswords;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionTokens;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.Map;
import org.jboss.logging.Logger;

/**
 * Makes sure the console can get its first admin, at start. There is no default password: if no active admin exists,
 * the admin comes from {@code console.initial-admin.*} (its password must be changed at the first login), or the console
 * goes into setup mode: a random token is written to {@code <data-dir>/setup-token}, readable only by the console's
 * user, and {@code /setup} creates the admin with it. Only the token's hash is stored; the log says where the file is,
 * never the token. The admin tool can always create an admin as well.
 */
public final class FirstAdmin {

    private static final Logger LOG = Logger.getLogger(FirstAdmin.class);
    static final String TOKEN_FILE = "setup-token";

    private final ConsoleUsers users;
    private final SetupTokens tokens;
    private final AuditLog audit;
    private final PasswordHashes hashes;
    private final SetupConfig config;
    private final String host;

    private volatile boolean setupMode;
    private volatile Path tokenFile;

    public FirstAdmin(ConsoleUsers users, SetupTokens tokens, AuditLog audit, PasswordHashes hashes, SetupConfig config, String host) {
        this.users = users;
        this.tokens = tokens;
        this.audit = audit;
        this.hashes = hashes;
        this.config = config;
        this.host = host;
    }

    /** This machine's name, as recorded with a setup token. */
    public static String localHost() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "unknown";
        }
    }

    /** At start: nothing to do, the initial admin, or setup mode. A bad initial-admin setting stops the console. */
    public void start(Instant now) {
        if (users.anyActiveAdmin()) {
            config.initialAdmin().name().ifPresent(n -> LOG.infof("console.initial-admin.* ignored: there is an admin already"));
            return;
        }
        if (config.initialAdmin().name().isPresent()) {
            createInitialAdmin(config.initialAdmin().name().get(), now);
            return;
        }
        startSetup(now);
    }

    private void createInitialAdmin(String name, Instant now) {
        String problem = OperatorNames.problemWith(name);
        if (problem != null) {
            throw new IllegalStateException("console.initial-admin.name: " + problem);
        }
        Path file = config.initialAdmin().passwordFile().orElseThrow(() ->
                new IllegalStateException("console.initial-admin.name needs console.initial-admin.password-file"));
        String password;
        try {
            password = Files.readString(file, StandardCharsets.UTF_8).stripTrailing();
        } catch (IOException e) {
            throw new IllegalStateException("console.initial-admin.password-file: cannot read " + file + ": " + e.getMessage(), e);
        }
        problem = hashes.problemWith(password);
        if (problem != null) {
            throw new IllegalStateException("console.initial-admin.password-file: " + problem);
        }
        if (users.createFirstAdmin(new NewOperator(name, "", "admin", hashes.hashNew(password), true, null, "system"), now)) {
            record(now, null, name, "Created the first admin " + name + " from the initial-admin settings", Map.of("host", host));
            LOG.infof("created the first admin %s from console.initial-admin.*; its password must be changed at the first login", name);
        }
    }

    private void startSetup(Instant now) {
        setupMode = true;
        var pending = tokens.pending(now);
        if (pending.isPresent() && !pending.get().madeBy().equals(host)) {
            LOG.warnf("No admin yet. The setup token was made by %s at %s: read %s there and open /setup",
                    pending.get().madeBy(), pending.get().createdAt(), config.dataDir().resolve(TOKEN_FILE));
            return;
        }
        String token = TemporaryPasswords.generate(6);
        tokens.replace(SessionTokens.hash(token), host, now, now.plus(config.setup().tokenValid()));
        Path file = config.dataDir().resolve(TOKEN_FILE);
        try {
            write(file, token);
            tokenFile = file;
            LOG.warnf("No admin yet. Open /setup and enter the token in %s (valid %s), or create one with the admin tool",
                    file, config.setup().tokenValid());
        } catch (IOException e) {
            LOG.errorf("No admin yet, and the setup token could not be written to %s (%s). Create an admin with the admin"
                    + " tool, or give console.initial-admin.*", file, e.getMessage());
        }
    }

    /** Writes the token so only this user can read it, replacing an older file. */
    static void write(Path file, String token) throws IOException {
        Files.createDirectories(file.getParent());
        Files.deleteIfExists(file);
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(file);
        }
        Files.writeString(file, token + "\n", StandardCharsets.UTF_8);
    }

    /** Whether the console offers setup: no active admin yet. Checks again each time until one exists. */
    public boolean setupMode() {
        if (setupMode && users.anyActiveAdmin()) {
            finishSetup();
        }
        return setupMode;
    }

    /** What the setup page decided. */
    public enum Outcome {
        CREATED,
        WRONG_TOKEN,
        BAD_NAME,
        BAD_PASSWORD,
        ADMIN_EXISTS
    }

    /** The setup page: the token from the file, the admin's name, full name and password (twice). */
    public Outcome setUp(String token, String name, String fullName, String password, String again, String address, Instant now) {
        String hash = SessionTokens.hash(token == null ? "" : token.strip());
        if (!tokens.valid(hash, now)) {
            record(now, null, null, "Wrong setup token", Map.of());
            return Outcome.WRONG_TOKEN;
        }
        if (OperatorNames.problemWith(name) != null) {
            return Outcome.BAD_NAME;
        }
        if (password == null || !password.equals(again) || hashes.problemWith(password) != null) {
            return Outcome.BAD_PASSWORD;
        }
        String full = fullName == null ? "" : fullName.strip();
        if (!users.createFirstAdmin(new NewOperator(name, full, "admin", hashes.hashNew(password), false, null, "setup page"), now)) {
            finishSetup();
            return Outcome.ADMIN_EXISTS;
        }
        tokens.use(hash, now);
        record(now, address, name, "Created the first admin " + name + " from the setup page", Map.of());
        finishSetup();
        return Outcome.CREATED;
    }

    private void finishSetup() {
        setupMode = false;
        Path file = tokenFile;
        tokenFile = null;
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                LOG.warnf("could not delete %s: %s", file, e.getMessage());
            }
        }
    }

    private void record(Instant now, String address, String object, String sentence, Map<String, String> details) {
        audit.record(new AuditEntry(now, "system", address, AuditEntry.Kind.SECURITY, "Team",
                object == null ? null : "operator", object, null, sentence, details));
    }
}
