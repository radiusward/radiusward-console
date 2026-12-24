/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.codes.CodeService;
import io.radiusward.console.session.SessionStore.Stage;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Checks a name and password. Every refusal gives the same answer, and an unknown name still costs one bcrypt check
 * against a hash of the same cost, so neither the answer nor its time tells whether a name exists, is disabled or is
 * locked; the audit log, which only admins read, records the real reason. Wrong passwords count towards a lock of the
 * operator ({@link ConsoleUsers#recordFailure}) and a wait for the address ({@link Throttle}).
 */
public final class Authenticator {

    static final String AREA = "Sign-in";
    static final int MAX_NAME_IN_LOG = 64;

    private final ConsoleUsers users;
    private final AuditLog audit;
    private final java.util.function.IntSupplier lockAfter;
    private final java.util.function.Supplier<Duration> lockFor;
    private final Throttle throttle;
    private final String dummyHash;
    private final CodeService codes;
    /** Why a password sign-in of this account is refused (it signs in through the provider), or {@code null}. */
    private java.util.function.Function<Account, String> passwordRefusal = a -> null;

    /** Without one-time codes (tests of the password rules). */
    public Authenticator(
            ConsoleUsers users,
            AuditLog audit,
            PasswordHashes hashes,
            int lockAfter,
            Duration lockFor,
            Throttle throttle) {
        this(users, audit, hashes, lockAfter, lockFor, throttle, null);
    }

    public Authenticator(
            ConsoleUsers users,
            AuditLog audit,
            PasswordHashes hashes,
            int lockAfter,
            Duration lockFor,
            Throttle throttle,
            CodeService codes) {
        this(users, audit, hashes, () -> lockAfter, () -> lockFor, throttle, codes);
    }

    /** The lock read at each wrong password, so a change in Settings applies at once. */
    public Authenticator(
            ConsoleUsers users,
            AuditLog audit,
            PasswordHashes hashes,
            java.util.function.IntSupplier lockAfter,
            java.util.function.Supplier<Duration> lockFor,
            Throttle throttle,
            CodeService codes) {
        this.codes = codes;
        this.users = users;
        this.audit = audit;
        this.lockAfter = lockAfter;
        this.lockFor = lockFor;
        this.throttle = throttle;
        this.dummyHash = hashes.rehash(UUID.randomUUID().toString());
    }

    /** Single sign-on: refuses password sign-ins the provider's members and (if so set) non-admins must not make. */
    public Authenticator passwordRefusal(java.util.function.Function<Account, String> refusal) {
        this.passwordRefusal = refusal;
        return this;
    }

    public SignIn signIn(String name, String password, String address, String userAgent, Instant now) {
        if (name == null || name.isBlank() || password == null || password.isEmpty() || PasswordHashes.tooLong(password)) {
            return new SignIn.Refused();
        }
        Duration wait = throttle.waitFor(address, now);
        if (!wait.isZero()) {
            return new SignIn.Wait(wait); // not recorded: during an attack these would flood the log
        }
        Optional<Account> found = users.find(name);
        boolean right = PasswordHashes.matches(password, found.map(Account::passwordHash).orElse(dummyHash));
        if (found.isEmpty()) {
            throttle.failure(address, now);
            record(now, null, address, name, "Login with an unknown name: " + shown(name), Map.of());
            return new SignIn.Refused();
        }
        Account a = found.get();
        if (!a.active()) {
            record(now, null, address, a.name(),
                    "Refused a login of " + a.name() + ": the account is " + a.status().column(), Map.of());
            return new SignIn.Refused();
        }
        String refused = passwordRefusal.apply(a);
        if (refused != null) {
            record(now, null, address, a.name(), "Refused a password login of " + a.name() + ": " + refused, Map.of());
            return new SignIn.Refused();
        }
        if (a.lockedAt(now)) {
            long minutes = Math.max(1, Duration.between(now, a.lockedUntil()).toSeconds() / 60 + 1);
            record(now, null, address, a.name(),
                    "Refused a login of " + a.name() + ": locked for " + minutes + " more min",
                    Map.of("lockedUntil", a.lockedUntil().toString()));
            return new SignIn.Refused();
        }
        if (!right) {
            throttle.failure(address, now);
            ConsoleUsers.Failures f = users.recordFailure(a.name(), now, lockAfter.getAsInt(), lockFor.get());
            boolean locked = f.lockedUntil() != null && f.lockedUntil().isAfter(now);
            record(now, null, address, a.name(),
                    "Wrong password for " + a.name() + " (" + ordinal(f.count()) + " try"
                            + (locked ? "; locked for " + lockFor.get().toMinutes() + " min)" : ")"),
                    locked ? Map.of("try", Integer.toString(f.count()), "lockedUntil", f.lockedUntil().toString())
                            : Map.of("try", Integer.toString(f.count())));
            return new SignIn.Refused();
        }
        if (a.temporaryPasswordExpiredAt(now)) {
            record(now, null, address, a.name(),
                    "Refused a login of " + a.name() + ": the temporary password has expired",
                    Map.of("expiredAt", a.passwordExpiresAt().toString()));
            return new SignIn.Refused();
        }
        throttle.success(address);
        users.upgradeHash(a.name(), password);
        Stage stage = a.passwordTemporary() ? Stage.PASSWORD_CHANGE : afterPassword(a);
        String sentence = switch (stage) {
            case PASSWORD_CHANGE -> "Logged in with a temporary password";
            case CODE -> "Password right; asked for the one-time code";
            case CODE_SETUP -> "Password right; setting up a one-time code";
            case FULL -> "Logged in";
        };
        if (stage == Stage.FULL || stage == Stage.PASSWORD_CHANGE) {
            users.recordSuccess(a.name(), now);
        } else {
            users.unlock(a.name()); // the password was right; the login completes with the code
        }
        audit.record(new AuditEntry(now, a.name(), address, AuditEntry.Kind.SIGN_IN, AREA, "operator", a.name(), null, sentence,
                userAgent == null ? Map.of() : Map.of("browser", shorten(userAgent, 256))));
        return new SignIn.Success(a.name(), a.role(), stage);
    }

    /**
     * "Confirm it's you": the logged-in operator types their password again before a dangerous action. Wrong passwords
     * count towards the lock and the address's wait like at login; a right one is recorded, not as a new login.
     */
    public SignIn confirm(String name, String password, String address, Instant now) {
        return confirm(name, password, address, now, true);
    }

    /**
     * Like {@link #confirm(String, String, String, Instant)}; {@code recordSuccess} false when the caller records the
     * action itself (changing one's own password).
     */
    public SignIn confirm(String name, String password, String address, Instant now, boolean recordSuccess) {
        return confirm(name, password, address, now, recordSuccess, null);
    }

    /** Like the above; {@code action} what the password confirms, in the audit log's words, or {@code null}. */
    public SignIn confirm(String name, String password, String address, Instant now, boolean recordSuccess,
            String action) {
        if (password == null || password.isEmpty() || PasswordHashes.tooLong(password)) {
            return new SignIn.Refused();
        }
        Duration wait = throttle.waitFor(address, now);
        if (!wait.isZero()) {
            return new SignIn.Wait(wait);
        }
        Optional<Account> found = users.find(name).filter(Account::active);
        boolean right = PasswordHashes.matches(password, found.map(Account::passwordHash).orElse(dummyHash));
        if (found.isEmpty() || found.get().lockedAt(now)) {
            return new SignIn.Refused();
        }
        if (!right) {
            throttle.failure(address, now);
            ConsoleUsers.Failures f = users.recordFailure(name, now, lockAfter.getAsInt(), lockFor.get());
            record(now, name, address, name, (recordSuccess ? "Wrong password when confirming "
                            + (action == null ? "an action" : "to " + action) + " ("
                            : "Wrong current password when changing the password (") + ordinal(f.count()) + " try)",
                    Map.of("try", Integer.toString(f.count())));
            return new SignIn.Refused();
        }
        users.clearFailures(name); // a right one: scattered typos over a day do not add up to a lock
        if (recordSuccess) {
            audit.record(new AuditEntry(now, name, address, AuditEntry.Kind.SECURITY, AREA, "operator", name, null,
                    action == null ? "Confirmed the password for a dangerous action"
                            : "Confirmed the password to " + action, Map.of()));
        }
        return new SignIn.Success(name, found.get().role(), Stage.FULL);
    }

    /** The stage after a right password: a code to enter or set up, or in. */
    public Stage afterPassword(Account a) {
        return codes == null ? Stage.FULL : codes.afterPassword(a.name(), a.role());
    }

    /**
     * The one-time code (or a recovery code) after the password, or to confirm a dangerous action. Wrong codes count
     * towards the lock and the address's wait like wrong passwords.
     */
    public SignIn checkCode(String name, String typed, String address, Instant now, boolean confirming) {
        Duration wait = throttle.waitFor(address, now);
        if (!wait.isZero()) {
            return new SignIn.Wait(wait);
        }
        Optional<Account> found = users.find(name).filter(Account::active);
        if (codes == null || found.isEmpty() || found.get().lockedAt(now)) {
            return new SignIn.Refused();
        }
        CodeService.Check check = codes.check(name, typed, now);
        if (check == CodeService.Check.WRONG) {
            throttle.failure(address, now);
            ConsoleUsers.Failures f = users.recordFailure(name, now, lockAfter.getAsInt(), lockFor.get());
            boolean locked = f.lockedUntil() != null && f.lockedUntil().isAfter(now);
            record(now, name, address, name, "Wrong one-time code for " + name + " (" + ordinal(f.count()) + " try"
                    + (locked ? "; locked for " + lockFor.get().toMinutes() + " min)" : ")"), Map.of("try", Integer.toString(f.count())));
            return new SignIn.Refused();
        }
        throttle.success(address);
        String how = check == CodeService.Check.RECOVERY
                ? "a recovery code (" + codes.recoveryLeft(name) + " left)" : "the one-time code";
        if (confirming) {
            audit.record(new AuditEntry(now, name, address, AuditEntry.Kind.SECURITY, AREA, "operator", name, null,
                    "Confirmed a dangerous action with " + how, Map.of()));
        } else {
            users.recordSuccess(name, now);
            audit.record(new AuditEntry(now, name, address, AuditEntry.Kind.SIGN_IN, AREA, "operator", name, null,
                    "Logged in with " + how, Map.of()));
        }
        return new SignIn.Success(name, found.get().role(), Stage.FULL);
    }

    /** Records the change of a temporary password at the first login. */
    public void changedTemporaryPassword(String name, String address, Instant now) {
        audit.record(new AuditEntry(now, name, address, AuditEntry.Kind.SECURITY, AREA, "operator", name, null,
                "Replaced the temporary password", Map.of()));
    }

    /** Records a logout; the session itself is ended by the caller. */
    public void loggedOut(String name, String address, Instant now) {
        audit.record(new AuditEntry(
                now, name, address, AuditEntry.Kind.SIGN_IN, AREA, "operator", name, null, "Logged out", Map.of()));
    }

    private void record(Instant now, String actor, String address, String object, String sentence, Map<String, String> details) {
        audit.record(new AuditEntry(now, actor, address, AuditEntry.Kind.SECURITY, AREA, "operator", shorten(object, MAX_NAME_IN_LOG),
                null, sentence, details));
    }

    /** A name as typed, safe to show: control characters gone, at most 64 characters (people type passwords there too). */
    static String shown(String name) {
        return shorten(name.replaceAll("\\p{Cntrl}", "?"), MAX_NAME_IN_LOG);
    }

    private static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    static String ordinal(int n) {
        int mod100 = n % 100;
        String suffix = mod100 >= 11 && mod100 <= 13 ? "th" : switch (n % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
        return n + suffix;
    }
}
