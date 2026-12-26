/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import io.quarkus.security.AuthenticationFailedException;
import io.quarkus.security.credential.PasswordCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.password.PasswordConfig;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.signin.ConsoleIdentityProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What admins do to operators in the Operators tab. Every change is one transaction with its audit entry (Quarkus'
 * {@code @Transactional}), and the rules hold here, not only in the page: nobody changes their own row, one active
 * admin always remains (checked while the admins are held, so two changes at once cannot both remove "the other"),
 * and dangerous actions need the password confirmed within the last 5 minutes.
 */
@ApplicationScoped
public class Operators {

    static final String AREA = "Team";
    public static final Duration STEP_UP_VALID = Duration.ofMinutes(5);
    public static final Duration RESTORABLE = Duration.ofDays(30);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    /** Who acts, from where, and when they last confirmed their password ({@code null}: not in this session). */
    public record Actor(String name, String sessionHash, String address, Instant stepUpAt) {

        public boolean stepUpFresh(Instant now) {
            return stepUpAt != null && stepUpAt.plus(STEP_UP_VALID).isAfter(now);
        }

        /** The same operator, who confirmed their password at {@code now}. */
        Actor confirmed(Instant now) {
            return new Actor(name, sessionHash, address, now);
        }
    }

    /** An action the rules refuse; the message is for the admin. */
    public static final class Refused extends RuntimeException {
        public Refused(String message) {
            super(message);
        }
    }

    /** The action needs the password confirmed first. */
    public static final class ConfirmFirst extends RuntimeException {
        public ConfirmFirst() {
            super("confirm your password first");
        }
    }

    /** Held around "is there another admin?" and the change that removes one. */
    private static final Object ADMINS = new Object();

    @Inject
    ConsoleUsers users;

    @Inject
    SessionStore sessions;

    @Inject
    AuditLog audit;

    @Inject
    PasswordHashes hashes;

    @Inject
    PasswordConfig passwords;

    @Inject
    IdentityProviderManager identities;

    @Inject
    io.radiusward.console.codes.CodeService codes;

    public List<Account> list() {
        return users.list();
    }

    public Account get(String name) {
        return users.find(name).orElseThrow(() -> new Refused("There is no team member " + name + "."));
    }

    /**
     * Checks the actor's password, and their one-time code if they have one, through Quarkus' security (the console's
     * identity provider) and marks the session confirmed. Outside any transaction: wrong tries must stay counted.
     *
     * @param action what it confirms, so the audit log says so: {@code delete virtual server x}; pages ask through {@link Acting}
     * @return whether the password was right
     */
    boolean confirm(Actor actor, String password, String code, String action) {
        if (!check(actor, password, ConsoleIdentityProvider.CONFIRM, action)) {
            return false;
        }
        if (needsCode(actor.name()) && !check(actor, code, ConsoleIdentityProvider.CONFIRM_CODE)) {
            return false;
        }
        sessions.markStepUp(actor.sessionHash(), Instant.now());
        return true;
    }

    /** Whether confirming asks for a one-time code too: the operator has one. */
    public boolean needsCode(String name) {
        return codes.enrolled(name);
    }

    private boolean check(Actor actor, String secret, String purpose) {
        return check(actor, secret, purpose, null);
    }

    private boolean check(Actor actor, String secret, String purpose, String action) {
        UsernamePasswordAuthenticationRequest request = new UsernamePasswordAuthenticationRequest(
                actor.name(), new PasswordCredential((secret == null ? "" : secret).toCharArray()));
        request.setAttribute(ConsoleIdentityProvider.PURPOSE, purpose);
        if (action != null) {
            request.setAttribute(ConsoleIdentityProvider.ACTION, action);
        }
        request.setAttribute(ConsoleIdentityProvider.ADDRESS, actor.address());
        try {
            identities.authenticateBlocking(request);
            return true;
        } catch (AuthenticationFailedException e) {
            return false;
        }
    }

    /** Adds an operator with a temporary password; returns the password, to be shown once. */
    @Transactional
    public String add(Actor actor, String name, String fullName, String role, Instant now) {
        return add(actor, name, fullName, role, null, now);
    }

    /** Adds a member, with an e-mail address ({@code null} or blank: none). Returns the temporary password. */
    @Transactional
    public String add(Actor actor, String name, String fullName, String role, String email, Instant now) {
        String problem = OperatorNames.problemWith(name);
        if (problem == null) {
            problem = OperatorNames.problemWithRole(role);
        }
        String address = EmailAddresses.clean(email);
        if (problem == null) {
            problem = EmailAddresses.problemWith(address);
        }
        if (problem != null) {
            throw new Refused(capital(problem) + ".");
        }
        users.find(name).ifPresent(a -> {
            throw new Refused(a.status() == Account.Status.DELETED
                    ? "The name " + name + " belongs to a deleted team member until " + DAY.format(a.deletedAt().plus(RESTORABLE))
                            + "; restore it, or choose another name."
                    : "The name " + name + " is taken.");
        });
        if (role.equals("admin")) {
            stepUp(actor, now);
        }
        String password = TemporaryPasswords.password();
        users.create(new NewOperator(name, clean(fullName), role, hashes.hashNew(password), true,
                now.plus(passwords.temporaryValid()), actor.name()), now);
        if (address != null) {
            users.setEmail(name, address);
        }
        record(actor, now, AuditEntry.Kind.CHANGE, name, "Added " + name + " to the team (" + role + ")");
        return password;
    }

    /** Whether the member comes from the sign-on provider (its name, role, e-mail and password are kept there). */
    public boolean fromProvider(String name) {
        return users.ssoSubject(name).isPresent();
    }

    private void notFromProvider(String name) {
        if (fromProvider(name)) {
            throw new Refused(name + " signs in through the sign-on provider: change it there; it applies at the next sign-in.");
        }
    }

    /** A member's e-mail address, if an admin set one. */
    public java.util.Optional<String> email(String name) {
        return users.email(name);
    }

    /** Saves the full name and role. Granting or taking away admin needs the password confirmed. */
    @Transactional
    public void save(Actor actor, String name, String fullName, String role, Instant now) {
        save(actor, name, fullName, role, null, now);
    }

    /**
     * Saves the full name, role and e-mail address ({@code null}: leave the address as it is; blank: remove it).
     * Granting or taking away admin needs the password confirmed.
     */
    @Transactional
    public void save(Actor actor, String name, String fullName, String role, String email, Instant now) {
        Account a = changeable(actor, name);
        notFromProvider(name);
        if (OperatorNames.problemWithRole(role) != null) {
            throw new Refused("The role is viewer, operator or admin.");
        }
        String emailBefore = users.email(name).orElse(null);
        String emailAfter = email == null ? emailBefore : EmailAddresses.clean(email);
        String emailProblem = EmailAddresses.problemWith(emailAfter);
        if (emailProblem != null) {
            throw new Refused(capital(emailProblem) + ".");
        }
        String full = clean(fullName);
        boolean emailChanges = !java.util.Objects.equals(emailBefore, emailAfter);
        if (full.equals(a.fullName()) && role.equals(a.role()) && !emailChanges) {
            return;
        }
        boolean adminChanges = role.equals("admin") != a.role().equals("admin");
        if (adminChanges) {
            stepUp(actor, now);
        }
        synchronized (ADMINS) {
            if (a.role().equals("admin") && !role.equals("admin")) {
                keepAnAdmin(a);
            }
            users.updateProfile(name, full, role);
        }
        if (emailChanges) {
            users.setEmail(name, emailAfter);
        }
        StringBuilder what = new StringBuilder();
        if (!role.equals(a.role())) {
            what.append("role ").append(a.role()).append(" → ").append(role);
        }
        if (!full.equals(a.fullName())) {
            what.append(what.isEmpty() ? "" : ", ").append("full name \"").append(full).append('"');
        }
        if (emailChanges) {
            what.append(what.isEmpty() ? "" : ", ").append(emailAfter == null ? "e-mail address removed" : "e-mail address " + emailAfter);
        }
        Map<String, String> details = new java.util.LinkedHashMap<>();
        details.put("roleBefore", a.role());
        details.put("roleAfter", role);
        if (emailChanges) {
            details.put("e-mailBefore", emailBefore == null ? "none" : emailBefore);
            details.put("e-mailAfter", emailAfter == null ? "none" : emailAfter);
        }
        audit.record(new AuditEntry(now, actor.name(), actor.address(), AuditEntry.Kind.CHANGE, AREA, "operator", name, null,
                "Changed " + name + ": " + what, details));
    }

    /** A new temporary password; the operator's sessions end. Returns the password, to be shown once. */
    @Transactional
    public String resetPassword(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        notFromProvider(name);
        notDeleted(a);
        stepUp(actor, now);
        String password = TemporaryPasswords.password();
        users.setPassword(name, hashes.hashNew(password), true, now.plus(passwords.temporaryValid()), now);
        int ended = sessions.deleteAllOf(name);
        record(actor, now, AuditEntry.Kind.SECURITY, name, "Reset the password of " + name + sessionsEnded(ended));
        return password;
    }

    /** Removes the operator's one-time code; their sessions end and the next login sets a new one up. */
    @Transactional
    public void resetCode(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        notFromProvider(name);
        notDeleted(a);
        if (!codes.enrolled(name)) {
            throw new Refused(name + " has no one-time code.");
        }
        stepUp(actor, now);
        codes.clear(name);
        int ended = sessions.deleteAllOf(name);
        record(actor, now, AuditEntry.Kind.SECURITY, name, "Reset the one-time code of " + name + sessionsEnded(ended));
    }

    @Transactional
    public void disable(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        if (a.status() != Account.Status.ACTIVE) {
            throw new Refused(name + " is not active.");
        }
        stepUp(actor, now);
        synchronized (ADMINS) {
            if (a.role().equals("admin")) {
                keepAnAdmin(a);
            }
            users.setStatus(name, Account.Status.DISABLED);
        }
        int ended = sessions.deleteAllOf(name);
        record(actor, now, AuditEntry.Kind.CHANGE, name, "Disabled " + name + sessionsEnded(ended));
    }

    @Transactional
    public void enable(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        if (a.status() != Account.Status.DISABLED) {
            throw new Refused(name + " is not disabled.");
        }
        users.setStatus(name, Account.Status.ACTIVE);
        record(actor, now, AuditEntry.Kind.CHANGE, name, "Enabled " + name);
    }

    @Transactional
    public void delete(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        notDeleted(a);
        stepUp(actor, now);
        synchronized (ADMINS) {
            if (a.role().equals("admin") && a.active()) {
                keepAnAdmin(a);
            }
            users.markDeleted(name, actor.name(), now);
        }
        int ended = sessions.deleteAllOf(name);
        record(actor, now, AuditEntry.Kind.DELETE, name, "Deleted " + name + " (restorable until "
                + DAY.format(now.plus(RESTORABLE)) + ")" + sessionsEnded(ended));
    }

    @Transactional
    public void restore(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        if (a.status() != Account.Status.DELETED) {
            throw new Refused(name + " is not deleted.");
        }
        if (a.deletedAt() != null && !a.deletedAt().plus(RESTORABLE).isAfter(now)) {
            throw new Refused(name + " was deleted more than 30 days ago.");
        }
        stepUp(actor, now);
        users.restore(name);
        record(actor, now, AuditEntry.Kind.CHANGE, name, "Restored " + name);
    }

    @Transactional
    public void unlock(Actor actor, String name, Instant now) {
        Account a = changeable(actor, name);
        if (!a.lockedAt(now)) {
            throw new Refused(name + " is not locked.");
        }
        users.unlock(name);
        record(actor, now, AuditEntry.Kind.SECURITY, name, "Unlocked " + name);
    }

    public List<SessionStore.Info> sessionsOf(String name, Instant now) {
        return sessions.listOf(name, now);
    }

    public Map<String, Integer> sessionCounts(Instant now) {
        return sessions.counts(now);
    }

    @Transactional
    public void endSession(Actor actor, String name, String id, Instant now) {
        changeable(actor, name);
        SessionStore.Info info = sessions.listOf(name, now).stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new Refused("That session has already ended."));
        sessions.deleteOne(name, id);
        record(actor, now, AuditEntry.Kind.SECURITY, name, "Ended a session of " + name
                + (info.address() == null ? "" : " from " + info.address()));
    }

    @Transactional
    public void endAllSessions(Actor actor, String name, Instant now) {
        changeable(actor, name);
        stepUp(actor, now);
        int ended = sessions.deleteAllOf(name);
        record(actor, now, AuditEntry.Kind.SECURITY, name, "Logged " + name + " out everywhere (" + ended
                + (ended == 1 ? " session)" : " sessions)"));
    }

    /** The nightly purge: operators deleted more than 30 days ago are gone for good; the audit log keeps their names. */
    @Transactional
    public List<String> purge(Instant now) {
        List<String> gone = users.purgeDeletedBefore(now.minus(RESTORABLE));
        for (String name : gone) {
            audit.record(new AuditEntry(now, "system", null, AuditEntry.Kind.DELETE, AREA, "operator", name, null,
                    "Purged " + name + ", deleted more than 30 days ago", Map.of()));
        }
        return gone;
    }

    private Account changeable(Actor actor, String name) {
        if (actor.name().equals(name)) {
            throw new Refused("You can't change your own row here; your password and sessions are in My account.");
        }
        return get(name);
    }

    private static void notDeleted(Account a) {
        if (a.status() == Account.Status.DELETED) {
            throw new Refused(a.name() + " is deleted; restore it first.");
        }
    }

    private void stepUp(Actor actor, Instant now) {
        if (!actor.stepUpFresh(now)) {
            throw new ConfirmFirst();
        }
    }

    /**
     * Refuses to remove {@code admin}'s admin rights if it is the last active admin. Called with {@link #ADMINS} held
     * around the check and the change (one process); in PostgreSQL {@link ConsoleUsers#lockAdmins()} also holds every
     * replica until the transaction ends.
     */
    private void keepAnAdmin(Account admin) {
        users.lockAdmins();
        Account now = get(admin.name());
        if (now.active() && now.role().equals("admin") && users.countActiveAdmins() <= 1) {
            throw new Refused(admin.name() + " is the last active admin; make someone else admin first.");
        }
    }

    private void record(Actor actor, Instant now, AuditEntry.Kind kind, String name, String sentence) {
        audit.record(new AuditEntry(now, actor.name(), actor.address(), kind, AREA, "operator", name, null, sentence, Map.of()));
    }

    private static String sessionsEnded(int n) {
        return n == 0 ? "" : " (" + n + (n == 1 ? " session ended)" : " sessions ended)");
    }

    private static String clean(String s) {
        return s == null ? "" : s.strip();
    }

    private static String capital(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
