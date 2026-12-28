/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.admin;

import io.quarkus.runtime.configuration.DurationConverter;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.audit.JdbcAuditLog;
import io.radiusward.console.codes.OneTimeCodes;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.JdbcConsoleUsers;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.OperatorNames;
import io.radiusward.console.operator.TemporaryPasswords;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.JdbcSessionStore;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.setup.FirstAdmin;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The console's break-glass tool: lists, creates, unlocks and enables operators and gives temporary passwords,
 * straight in the database, so it works when no admin can log in. It reads the console's own settings (environment,
 * {@code config/application.properties}, the built-in {@code application.properties}) and does not start the web
 * server. Every change is in the audit log, with the host and the user who ran it.
 *
 * <pre>radiusward-console admin list</pre>
 */
public final class AdminTool {

    static final String USAGE = """
            Usage: AdminTool <command>
              list                                       every operator and its state
              create <name> --role <role> [--full-name "…"] [--email <address>]
                                                         a new operator with a temporary password (shown once)
              reset-password <name>                      a temporary password; ends the operator's sessions
              reset-code <name>                          removes the one-time code; the next login sets a new one up
              unlock <name>                              ends a lock after wrong passwords
              enable <name>                              a disabled or deleted operator can log in again
              set-email <name> <address>                 where password reset links go (if resets by e-mail are on)
              remove-email <name>                        no address: no reset by e-mail
            Roles: viewer, operator, admin. A temporary password works for one login, which sets a new one.""";

    private final ConsoleUsers users;
    private final SessionStore sessions;
    private final AuditLog audit;
    private final PasswordHashes hashes;
    private final Duration temporaryValid;
    private final String who;
    private final OneTimeCodes codes;

    /** @param who where the tool runs, for the audit log: "host x as user y" */
    public AdminTool(ConsoleUsers users, SessionStore sessions, AuditLog audit, PasswordHashes hashes, Duration temporaryValid, String who,
            OneTimeCodes codes) {
        this.codes = codes;
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
        this.hashes = hashes;
        this.temporaryValid = temporaryValid;
        this.who = who;
    }

    /** @return the exit code: 0 done, 1 refused, 2 wrong usage */
    public int run(List<String> args, PrintStream out, PrintStream err, Instant now) {
        if (args.isEmpty()) {
            err.println(USAGE);
            return 2;
        }
        String command = args.getFirst();
        List<String> rest = args.subList(1, args.size());
        try {
            return switch (command) {
                case "list" -> list(out);
                case "create" -> create(rest, out, err, now);
                case "reset-password" -> one(rest, err, name -> resetPassword(name, out, now));
                case "unlock" -> one(rest, err, name -> unlock(name, out, now));
                case "reset-code" -> one(rest, err, name -> resetCode(name, out, now));
                case "enable" -> one(rest, err, name -> enable(name, out, now));
                case "set-email" -> setEmail(rest, out, err, now);
                case "remove-email" -> one(rest, err, name -> removeEmail(name, out, now));
                case "help", "--help", "-h" -> {
                    out.println(USAGE);
                    yield 0;
                }
                default -> {
                    err.println("Unknown command " + command + ".\n" + USAGE);
                    yield 2;
                }
            };
        } catch (Refused r) {
            err.println(r.getMessage());
            return 1;
        }
    }

    private static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    private interface OnName {
        int apply(String name);
    }

    private int one(List<String> rest, PrintStream err, OnName action) {
        if (rest.size() != 1) {
            err.println(USAGE);
            return 2;
        }
        return action.apply(rest.getFirst());
    }

    private Account existing(String name) {
        return users.find(name).orElseThrow(() -> new Refused("There is no team member " + name + "."));
    }

    private int list(PrintStream out) {
        List<Account> all = users.list();
        out.printf("%-20s %-9s %-9s %-20s %s%n", "NAME", "ROLE", "STATUS", "LAST LOGIN", "NOTES");
        Instant now = Instant.now();
        for (Account a : all) {
            List<String> notes = new ArrayList<>();
            if (a.lockedAt(now)) {
                notes.add("locked until " + a.lockedUntil());
            }
            if (a.passwordTemporary()) {
                notes.add(a.temporaryPasswordExpiredAt(now) ? "temporary password expired" : "temporary password");
            }
            if (!a.fullName().isEmpty()) {
                notes.add(a.fullName());
            }
            users.email(a.name()).ifPresent(notes::add);
            out.printf("%-20s %-9s %-9s %-20s %s%n", a.name(), a.role(), a.status().column(),
                    a.lastLoginAt() == null ? "never" : a.lastLoginAt().toString().substring(0, 16).replace('T', ' '),
                    String.join(" · ", notes));
        }
        if (all.stream().noneMatch(a -> a.active() && a.role().equals("admin"))) {
            out.println("No active admin: create one with  create <name> --role admin");
        }
        return 0;
    }

    private int create(List<String> rest, PrintStream out, PrintStream err, Instant now) {
        String name = null;
        String role = null;
        String fullName = "";
        String email = null;
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            if (a.equals("--role") && i + 1 < rest.size()) {
                role = rest.get(++i);
            } else if (a.equals("--full-name") && i + 1 < rest.size()) {
                fullName = rest.get(++i).strip();
            } else if (a.equals("--email") && i + 1 < rest.size()) {
                email = io.radiusward.console.operator.EmailAddresses.clean(rest.get(++i));
            } else if (!a.startsWith("--") && name == null) {
                name = a;
            } else {
                err.println(USAGE);
                return 2;
            }
        }
        if (name == null || role == null) {
            err.println(USAGE);
            return 2;
        }
        String problem = OperatorNames.problemWith(name);
        if (problem == null) {
            problem = OperatorNames.problemWithRole(role);
        }
        if (problem == null) {
            problem = io.radiusward.console.operator.EmailAddresses.problemWith(email);
        }
        if (problem != null) {
            throw new Refused(Character.toUpperCase(problem.charAt(0)) + problem.substring(1) + ".");
        }
        if (users.find(name).isPresent()) {
            throw new Refused("The name " + name + " is taken.");
        }
        String password = TemporaryPasswords.password();
        users.create(new NewOperator(name, fullName, role, hashes.hashNew(password), true, now.plus(temporaryValid), "admin tool"), now);
        if (email != null) {
            users.setEmail(name, email);
        }
        record(now, AuditEntry.Kind.CHANGE, name, "Added " + name + " to the team (" + role
                + (email == null ? "" : ", e-mail " + email) + ") with the admin tool");
        temporary(out, name, password, "Created " + name + " (" + role + ").");
        return 0;
    }

    private int resetPassword(String name, PrintStream out, Instant now) {
        existing(name);
        String password = TemporaryPasswords.password();
        users.setPassword(name, hashes.hashNew(password), true, now.plus(temporaryValid), now);
        int ended = sessions.deleteAllOf(name);
        record(now, AuditEntry.Kind.SECURITY, name, "Reset the password of " + name + " with the admin tool ("
                + ended + (ended == 1 ? " session" : " sessions") + " ended)");
        temporary(out, name, password, "Reset the password of " + name + "; " + ended + " session(s) ended.");
        return 0;
    }

    private int resetCode(String name, PrintStream out, Instant now) {
        existing(name);
        if (codes.find(name).isEmpty()) {
            throw new Refused(name + " has no one-time code.");
        }
        codes.clear(name);
        int ended = sessions.deleteAllOf(name);
        record(now, AuditEntry.Kind.SECURITY, name, "Reset the one-time code of " + name + " with the admin tool ("
                + ended + (ended == 1 ? " session" : " sessions") + " ended)");
        out.println("Reset the one-time code of " + name + "; " + ended + " session(s) ended. The next login sets a new one up.");
        return 0;
    }

    private int unlock(String name, PrintStream out, Instant now) {
        existing(name);
        users.unlock(name);
        record(now, AuditEntry.Kind.SECURITY, name, "Unlocked " + name + " with the admin tool");
        out.println("Unlocked " + name + ".");
        return 0;
    }

    private int setEmail(List<String> rest, PrintStream out, PrintStream err, Instant now) {
        if (rest.size() != 2) {
            err.println(USAGE);
            return 2;
        }
        String name = rest.get(0);
        existing(name);
        String email = io.radiusward.console.operator.EmailAddresses.clean(rest.get(1));
        String problem = email == null ? "give an address, or use remove-email"
                : io.radiusward.console.operator.EmailAddresses.problemWith(email);
        if (problem != null) {
            throw new Refused(Character.toUpperCase(problem.charAt(0)) + problem.substring(1) + ".");
        }
        String before = users.email(name).orElse(null);
        if (email.equals(before)) {
            out.println(name + " already has the e-mail address " + email + ".");
            return 0;
        }
        users.setEmail(name, email);
        record(now, AuditEntry.Kind.CHANGE, name, "Changed " + name + ": e-mail address " + email + " with the admin tool",
                Map.of("e-mailBefore", before == null ? "none" : before, "e-mailAfter", email));
        out.println("Set the e-mail address of " + name + " to " + email + ".");
        return 0;
    }

    private int removeEmail(String name, PrintStream out, Instant now) {
        existing(name);
        String before = users.email(name).orElse(null);
        if (before == null) {
            out.println(name + " has no e-mail address.");
            return 0;
        }
        users.setEmail(name, null);
        record(now, AuditEntry.Kind.CHANGE, name, "Changed " + name + ": e-mail address removed with the admin tool",
                Map.of("e-mailBefore", before, "e-mailAfter", "none"));
        out.println("Removed the e-mail address of " + name + ".");
        return 0;
    }

    private int enable(String name, PrintStream out, Instant now) {
        Account a = existing(name);
        if (a.active()) {
            out.println(name + " is already active.");
            return 0;
        }
        users.setStatus(name, Account.Status.ACTIVE);
        record(now, AuditEntry.Kind.CHANGE, name, "Enabled " + name + " (was " + a.status().column() + ") with the admin tool");
        out.println("Enabled " + name + ".");
        return 0;
    }

    private void temporary(PrintStream out, String name, String password, String done) {
        out.println(done);
        out.println("Temporary password for " + name + " (shown only now; works for one login within "
                + span(temporaryValid) + ", which sets a new one):");
        out.println();
        out.println("    " + password);
        out.println();
    }

    /** {@code 7 days}, or {@code 12 hours} when not whole days. */
    static String span(Duration d) {
        boolean days = d.toHours() >= 24 && d.toHours() % 24 == 0;
        long n = days ? d.toDays() : d.toHours();
        return n == 0 ? d.toMinutes() + " minutes" : n + (days ? " day" : " hour") + (n == 1 ? "" : "s");
    }

    private void record(Instant now, AuditEntry.Kind kind, String name, String sentence) {
        record(now, kind, name, sentence, Map.of());
    }

    private void record(Instant now, AuditEntry.Kind kind, String name, String sentence, Map<String, String> extra) {
        Map<String, String> details = new java.util.LinkedHashMap<>(extra);
        details.put("tool", "admin tool");
        details.put("where", who);
        audit.record(new AuditEntry(now, "system", null, kind, "Team", "operator", name, null, sentence, details));
    }

    /** The console's settings as Quarkus reads them in production, without starting Quarkus. */
    static SmallRyeConfig config() throws IOException {
        SmallRyeConfigBuilder b = new SmallRyeConfigBuilder()
                .withProfile("prod")
                .addDefaultInterceptors()
                .addDefaultSources()
                .withSources(new io.radiusward.console.FileSecrets()) // X_FILE secrets, as in the console
                .withSources(new PropertiesConfigSource(AdminTool.class.getResource("/application.properties"), 250));
        Path local = Path.of("config", "application.properties");
        if (Files.isRegularFile(local)) {
            b.withSources(new PropertiesConfigSource(local.toUri().toURL(), 260));
        }
        return b.build();
    }

    public static void main(String[] args) throws Exception {
        // the libraries log through JBoss LogManager, as in the console; set before anything logs
        System.setProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager");
        System.exit(start(config(), List.of(args), System.out, System.err));
    }

    /** Runs {@code args} on the database and with the settings of {@code c}; the exit code as of {@link #run}. */
    static int start(SmallRyeConfig c, List<String> args, PrintStream out, PrintStream err) {
        PGSimpleDataSource db = new PGSimpleDataSource();
        db.setUrl(c.getValue("quarkus.datasource.jdbc.url", String.class));
        c.getOptionalValue("quarkus.datasource.username", String.class).ifPresent(db::setUser);
        c.getOptionalValue("quarkus.datasource.password", String.class).ifPresent(db::setPassword);
        Flyway.configure()
                .dataSource(db)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load()
                .migrate();
        // the settings as the console applies them: fixed by the configuration, else saved in Settings, else the default
        java.util.Map<String, io.radiusward.console.settings.SettingsStore.Row> saved =
                new io.radiusward.console.settings.JdbcSettingsStore(db).read().rows();
        int cost = Integer.parseInt(io.radiusward.console.settings.Settings.resolve(c, saved, "console.password.bcrypt-cost").strip());
        int min = Integer.parseInt(io.radiusward.console.settings.Settings.resolve(c, saved, "console.password.min-length").strip());
        Duration valid = DurationConverter.parseDuration(
                c.getOptionalValue("console.password.temporary-valid", String.class).orElse("7D"));
        Duration idle = io.radiusward.console.settings.SettingDef.parseDuration(
                io.radiusward.console.settings.Settings.resolve(c, saved, "console.session.idle-timeout"));
        Duration maxAge = io.radiusward.console.settings.SettingDef.parseDuration(
                io.radiusward.console.settings.Settings.resolve(c, saved, "console.session.max-age"));
        String who = "host " + FirstAdmin.localHost() + " as " + System.getProperty("user.name");
        AdminTool tool = new AdminTool(new JdbcConsoleUsers(db, new PasswordHashes(cost, min)), new JdbcSessionStore(db, idle, maxAge),
                new JdbcAuditLog(db), new PasswordHashes(cost, min), valid, who, new io.radiusward.console.codes.JdbcOneTimeCodes(db));
        return tool.run(args, out, err, Instant.now());
    }
}
