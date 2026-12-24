/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.sso;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.operator.EmailAddresses;
import io.radiusward.console.operator.NewOperator;
import io.radiusward.console.operator.OperatorNames;
import io.radiusward.console.password.PasswordHashes;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Who the provider signed in, as a team member: the provider's roles map to a console role; a first sign-in adds the
 * member, later ones bring the role, full name and e-mail address up to date (the provider is their source). Never
 * joined to a console account of the same name, never for a disabled or deleted member, and never so that the last
 * admin stops being one. Every refusal and change is in the audit log.
 */
@ApplicationScoped
public class SsoSignIn {

    static final String AREA = "Sign-in";

    @Inject
    SsoConfig sso;

    @Inject
    ConsoleUsers users;

    @Inject
    AuditLog audit;

    @Inject
    PasswordHashes hashes;

    /** What the provider said about the person. */
    public record Person(String subject, String username, String fullName, String email, Set<String> roles) {}

    public sealed interface Outcome {
        record Allowed(String name, String role) implements Outcome {}

        /** The page says only that it did not work; the audit log says why. */
        record Refused(String reason) implements Outcome {}
    }

    /** The console role and name the provider's answer leads to, without changing anything (the test sign-in). */
    public String role(Person p) {
        return sso.consoleRole(p.roles());
    }

    public Outcome signIn(Person p, String address, Instant now) {
        String name = consoleName(p.username());
        String shown = name.isEmpty() ? "(no name)" : name;
        String role = sso.consoleRole(p.roles());
        if (role == null) {
            return refuse(now, address, shown, "none of its roles " + p.roles() + " is mapped to a console role");
        }
        if (OperatorNames.problemWith(name) != null) {
            return refuse(now, address, shown, "its name can't be a console name (" + OperatorNames.problemWith(name) + ")");
        }
        Optional<Account> found = users.find(name);
        if (found.isEmpty()) {
            for (Account other : users.list()) {
                if (users.ssoSubject(other.name()).filter(p.subject()::equals).isPresent()) {
                    return refuse(now, address, shown, "the provider's account is linked to " + other.name() + " already");
                }
            }
            // an unusable password: never shown, never typed; such members sign in only through the provider
            users.create(new NewOperator(name, clean(p.fullName()), role, hashes.hashNew("sso:" + UUID.randomUUID()),
                    false, null, sso.label()), now);
            users.setSsoSubject(name, p.subject());
            email(p).ifPresent(e -> users.setEmail(name, e));
            record(now, address, name, AuditEntry.Kind.CHANGE, "Added " + name + " to the team (" + role + ") from " + sso.label());
        } else {
            Account a = found.get();
            Optional<String> subject = users.ssoSubject(name);
            if (subject.isEmpty()) {
                return refuse(now, address, name, "a console account has that name; the two are never joined");
            }
            if (!subject.get().equals(p.subject())) {
                return refuse(now, address, name, "the name belongs to another account of the provider");
            }
            if (!a.active()) {
                return refuse(now, address, name, "the member is " + a.status().column() + " in the console");
            }
            String newRole = role;
            if (a.role().equals("admin") && !role.equals("admin") && users.countActiveAdmins() <= 1) {
                newRole = "admin"; // the provider would take away the last admin: kept, and said so
                record(now, address, name, AuditEntry.Kind.SECURITY,
                        "Kept " + name + " as admin although " + sso.label() + " gives " + role + ": the console's last admin");
            }
            String full = clean(p.fullName());
            if (!newRole.equals(a.role()) || !full.equals(a.fullName())) {
                users.updateProfile(name, full, newRole);
                record(now, address, name, AuditEntry.Kind.CHANGE, "Changed " + name + " from " + sso.label() + ": "
                        + (newRole.equals(a.role()) ? "" : "role " + a.role() + " → " + newRole + (full.equals(a.fullName()) ? "" : ", "))
                        + (full.equals(a.fullName()) ? "" : "full name \"" + full + "\""));
            }
            Optional<String> email = email(p);
            if (email.isPresent() && !email.equals(users.email(name))) {
                users.setEmail(name, email.get());
            }
            role = newRole;
        }
        users.recordSuccess(name, now);
        record(now, address, name, AuditEntry.Kind.SIGN_IN, "Logged in with " + sso.label());
        return new Outcome.Allowed(name, role);
    }

    /**
     * The console name for the provider's username: as it is, lower-cased; a username like an e-mail address (some
     * providers sign in with one) that is not a console name gives its part before the {@code @}. Two people mapping to
     * one name are told apart by their subject: the second is refused.
     */
    public static String consoleName(String username) {
        String name = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
        int at = name.indexOf('@');
        if (OperatorNames.problemWith(name) != null && at > 0) {
            return name.substring(0, at);
        }
        return name;
    }

    private Outcome refuse(Instant now, String address, String name, String why) {
        audit.record(new AuditEntry(now, null, address, AuditEntry.Kind.SECURITY, AREA, "operator", name, null,
                "Refused a " + sso.label() + " sign-in of " + name + ": " + why, Map.of()));
        return new Outcome.Refused(why);
    }

    private void record(Instant now, String address, String name, AuditEntry.Kind kind, String sentence) {
        audit.record(new AuditEntry(now, name, address, kind, AREA, "operator", name, null, sentence, Map.of("via", sso.label())));
    }

    private static Optional<String> email(Person p) {
        String e = EmailAddresses.clean(p.email());
        return e == null || EmailAddresses.problemWith(e) != null ? Optional.empty() : Optional.of(e);
    }

    private static String clean(String fullName) {
        String s = fullName == null ? "" : fullName.strip().replaceAll("\\p{Cntrl}", "");
        return s.length() > 200 ? s.substring(0, 200) : s;
    }
}
