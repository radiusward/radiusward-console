/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console;

import io.quarkus.runtime.LaunchMode;
import io.quarkus.runtime.StartupEvent;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.audit.JdbcAuditLog;
import io.radiusward.console.audit.MemoryAuditLog;
import io.radiusward.console.codes.CodeService;
import io.radiusward.console.codes.JdbcOneTimeCodes;
import io.radiusward.console.codes.MemoryOneTimeCodes;
import io.radiusward.console.codes.OneTimeCodes;
import io.radiusward.console.codes.SecretBox;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.JdbcConsoleUsers;
import io.radiusward.console.operator.MemoryConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.JdbcSessionStore;
import io.radiusward.console.session.MemorySessionStore;
import io.radiusward.console.session.SessionConfig;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.setup.FirstAdmin;
import io.radiusward.console.setup.JdbcSetupTokens;
import io.radiusward.console.setup.MemorySetupTokens;
import io.radiusward.console.setup.SetupConfig;
import io.radiusward.console.setup.SetupTokens;
import io.radiusward.console.signin.Authenticator;
import io.radiusward.console.signin.LoginConfig;
import io.radiusward.console.signin.Throttle;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Where the console keeps operators, sessions and its audit log, from {@code console.store}: {@code jdbc}
 * (PostgreSQL; every replica sees the same) or {@code memory} (one process, lost at restart; development and tests
 * only). A production run with {@code memory} does not start: it could never have a second replica, and a restart
 * would forget every operator and the audit log. In memory the operators come from
 * {@code console.memory.operators.<name>=<role>}, each with its name as password.
 */
public class Stores {

    private static final Logger LOG = Logger.getLogger(Stores.class);
    static final String MEMORY_OPERATORS = "console.memory.operators.";

    enum Store {
        JDBC,
        MEMORY
    }

    @ConfigProperty(name = "console.store", defaultValue = "jdbc")
    Store store;

    @Produces
    @ApplicationScoped
    ConsoleUsers users(Instance<DataSource> db, PasswordHashes hashes, Config config) {
        Map<String, String> roles = new TreeMap<>();
        for (String key : config.getPropertyNames()) {
            if (key.startsWith(MEMORY_OPERATORS)) {
                roles.put(key.substring(MEMORY_OPERATORS.length()), config.getValue(key, String.class));
            }
        }
        refuseInProduction(store, roles, LaunchMode.current());
        return switch (store) {
            case JDBC -> new JdbcConsoleUsers(db.get(), hashes);
            case MEMORY -> {
                LOG.warnf("operators, sessions and the audit log are kept in memory (console.store=memory): %s", roles.keySet());
                yield new MemoryConsoleUsers(roles, hashes);
            }
        };
    }

    /** Memory is for development and tests only; production keeps everything in PostgreSQL. */
    static void refuseInProduction(Store store, Map<String, String> memoryOperators, LaunchMode mode) {
        if (mode != LaunchMode.NORMAL) {
            return;
        }
        if (store == Store.MEMORY) {
            throw new IllegalStateException("console.store=memory is for development and tests only: it keeps operators,"
                    + " sessions and the audit log in one process and loses them at restart. Use console.store=jdbc"
                    + " (PostgreSQL)");
        }
        if (!memoryOperators.isEmpty()) {
            throw new IllegalStateException("console.memory.operators is for development and tests only: their"
                    + " passwords are their names");
        }
    }

    @Produces
    @ApplicationScoped
    SessionStore sessions(SessionConfig config, Instance<DataSource> db, ConsoleUsers users, OneTimeCodes codes) {
        return switch (store) {
            case JDBC -> new JdbcSessionStore(db.get(), config::idleTimeout, config::maxAge);
            // a member from the sign-on provider counts as having a code: the provider does its second factor
            case MEMORY -> new MemorySessionStore(config::idleTimeout, config::maxAge, users::find,
                    n -> codes.find(n).isPresent() || users.ssoSubject(n).isPresent());
        };
    }

    @Produces
    @ApplicationScoped
    io.radiusward.console.usage.UsageMonths usageMonths(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new io.radiusward.console.usage.JdbcUsageMonths(db.get());
            case MEMORY -> new io.radiusward.console.usage.MemoryUsageMonths();
        };
    }

    @Produces
    @ApplicationScoped
    io.radiusward.console.bulk.BulkRuns bulkRuns(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new io.radiusward.console.bulk.JdbcBulkRuns(db.get());
            case MEMORY -> new io.radiusward.console.bulk.MemoryBulkRuns();
        };
    }

    @Produces
    @ApplicationScoped
    AuditLog audit(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new JdbcAuditLog(db.get());
            case MEMORY -> new MemoryAuditLog();
        };
    }

    @Produces
    @ApplicationScoped
    SecretBox secrets(
            @ConfigProperty(name = "console.data-dir", defaultValue = "/var/lib/radiusward-console") Path dataDir,
            @ConfigProperty(name = "console.secrets.key-file") Optional<Path> keyFile) {
        return SecretBox.fromFile(keyFile.orElse(dataDir.resolve("secrets.key")));
    }

    @Produces
    @ApplicationScoped
    OneTimeCodes oneTimeCodes(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new JdbcOneTimeCodes(db.get());
            case MEMORY -> new MemoryOneTimeCodes();
        };
    }

    @Produces
    @ApplicationScoped
    CodeService codes(
            OneTimeCodes codes,
            SecretBox secrets,
            AuditLog audit,
            io.radiusward.console.settings.Settings settings,
            @ConfigProperty(name = "console.codes.issuer", defaultValue = "radiusward console") String issuer) {
        // who needs a code comes from Settings ("none": nobody), read at each sign-in
        return new CodeService(codes, secrets, audit,
                () -> settings.roles(io.radiusward.console.settings.SettingsRegistry.CODES_FOR), issuer);
    }

    @Produces
    @ApplicationScoped
    io.radiusward.console.reset.PasswordResets passwordResets(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new io.radiusward.console.reset.JdbcPasswordResets(db.get());
            case MEMORY -> new io.radiusward.console.reset.MemoryPasswordResets();
        };
    }

    @Produces
    @ApplicationScoped
    io.radiusward.console.settings.SettingsStore settingsStore(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new io.radiusward.console.settings.JdbcSettingsStore(db.get());
            case MEMORY -> new io.radiusward.console.settings.MemorySettingsStore();
        };
    }

    @Produces
    @ApplicationScoped
    SetupTokens setupTokens(Instance<DataSource> db) {
        return switch (store) {
            case JDBC -> new JdbcSetupTokens(db.get());
            case MEMORY -> new MemorySetupTokens();
        };
    }

    @Produces
    @ApplicationScoped
    FirstAdmin firstAdmin(
            ConsoleUsers users,
            SetupTokens tokens,
            AuditLog audit,
            PasswordHashes hashes,
            @ConfigProperty(name = "console.data-dir", defaultValue = "/var/lib/radiusward-console") Path dataDir,
            @ConfigProperty(name = "console.initial-admin.name") Optional<String> name,
            @ConfigProperty(name = "console.initial-admin.password-file") Optional<Path> passwordFile,
            @ConfigProperty(name = "console.setup.token-valid", defaultValue = "24H") Duration tokenValid) {
        SetupConfig config = new SetupConfig() {
            public Path dataDir() {
                return dataDir;
            }

            public InitialAdmin initialAdmin() {
                return new InitialAdmin() {
                    public Optional<String> name() {
                        return name.filter(n -> !n.isBlank());
                    }

                    public Optional<Path> passwordFile() {
                        return passwordFile;
                    }
                };
            }

            public Setup setup() {
                return () -> tokenValid;
            }
        };
        return new FirstAdmin(users, tokens, audit, hashes, config, FirstAdmin.localHost());
    }

    /** At start, after the migrations: the first admin, or setup mode; and a console.time-zone that exists. */
    void start(
            @Observes StartupEvent event,
            FirstAdmin firstAdmin,
            @ConfigProperty(name = "console.time-zone", defaultValue = "UTC") String timeZone) {
        if (io.radiusward.console.ViewerZone.parse(timeZone).isEmpty()) {
            throw new IllegalStateException("console.time-zone: " + timeZone + " is not a time zone (e.g. UTC or Europe/Berlin)");
        }
        firstAdmin.start(Instant.now());
    }

    @Produces
    @ApplicationScoped
    Authenticator authenticator(ConsoleUsers users, AuditLog audit, PasswordHashes hashes, LoginConfig login, CodeService codes,
            io.radiusward.console.sso.SsoConfig sso) {
        return new Authenticator(users, audit, hashes, login::lockAfter, login::lockFor, new Throttle(login::throttleAfter), codes)
                .passwordRefusal(a -> users.ssoSubject(a.name()).isPresent()
                        ? "signs in with " + sso.label() + " only"
                        : sso.passwordAllowed(a.role()) ? null
                        : "while " + sso.label() + " sign-in is on, console passwords are for admins only");
    }
}
