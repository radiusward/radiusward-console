/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.operator.Account;
import io.radiusward.console.operator.ConsoleUsers;
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.session.SessionTokens;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Password reset by e-mail (README: Password reset by e-mail). Asking for a link always looks the same to the person
 * asking; the audit log records what really happened. A link works once, until it expires, only while it is the
 * member's newest and their password has not changed since, and only for active members of the allowed roles who
 * still have an e-mail address. Opening it changes nothing; saving sets the password, ends a lock and every session,
 * and mails the member that it happened. One-time codes are never reset this way.
 */
@ApplicationScoped
public class PasswordReset {

    static final String AREA = "Sign-in";
    private static final int MAX_NAME_IN_LOG = 64;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    @Inject
    ResetConfig config;

    @Inject
    ConsoleUsers users;

    @Inject
    PasswordResets links;

    @Inject
    SessionStore sessions;

    @Inject
    AuditLog audit;

    @Inject
    PasswordHashes hashes;

    @Inject
    ResetMails mails;

    @ConfigProperty(name = "console.time-zone", defaultValue = "UTC")
    ZoneId consoleZone;

    private final AddressLimit addresses = new AddressLimit();

    /** The outcome of saving a new password. */
    public sealed interface Saved {
        record Done(String name) implements Saved {}

        /** The link no longer works (used, expired, replaced, or the account changed). */
        record Gone() implements Saved {}

        /** The password breaks a rule; the link still works. */
        record Problem(String message) implements Saved {}
    }

    public boolean enabled() {
        return config.enabled();
    }

    /** Whether members of {@code role} may reset by e-mail (it is on, and the role is allowed). */
    public boolean availableFor(String role) {
        return config.enabled() && config.allows(role);
    }

    /**
     * Someone asks for a link for {@code typedName}. Returns nothing on purpose: the page says the same for every
     * name. Sends a link only to an active member of an allowed role with an address, within the limits.
     */
    public void request(String typedName, String address, Instant now) {
        if (!config.enabled()) {
            return;
        }
        String name = typedName == null ? "" : typedName.strip();
        String shown = shown(name);
        if (!addresses.allow(address, config.perAddressPerHour(), now)) {
            record(now, null, address, shown, "No password reset link sent for " + shown + ": too many requests from this address");
            return;
        }
        Optional<Account> found = name.isEmpty() ? Optional.empty() : users.find(name);
        if (found.isEmpty()) {
            record(now, null, address, shown, "No password reset link sent for " + shown + ": no such team member");
            return;
        }
        Account a = found.get();
        Optional<String> email = users.email(name);
        String refused = !a.active() ? "the account is " + a.status().column()
                : !config.allows(a.role()) ? (a.role().equals("admin")
                        ? "admins don't reset by e-mail (another admin or the admin tool does)"
                        : a.role() + "s don't reset by e-mail")
                : email.isEmpty() ? "no e-mail address"
                : links.countSince(name, now.minus(Duration.ofHours(1))) >= config.perNamePerHour()
                        ? "already " + config.perNamePerHour() + " links in the last hour"
                        : null;
        if (refused != null) {
            record(now, null, address, name, "No password reset link sent for " + name + ": " + refused);
            return;
        }
        String token = SessionTokens.newToken();
        Instant until = now.plus(config.linkValid());
        links.issue(SessionTokens.hash(token), name, now, until, address);
        mails.resetLink(email.get(), about(a, now, until, address), config.publicUrl() + "/reset/" + token);
        record(now, null, address, name, "Sent a password reset link to the e-mail address of " + name);
    }

    /** The member a link is for, while it works; opening it changes nothing. */
    public Optional<Account> open(String token, Instant now) {
        if (!config.enabled() || token == null || token.isEmpty() || token.length() > 100) {
            return Optional.empty();
        }
        return links.find(SessionTokens.hash(token)).flatMap(link -> works(link, now));
    }

    /** Saves a new password through the link. */
    public Saved save(String token, String password, String again, String address, Instant now) {
        Optional<Account> found = open(token, now);
        if (found.isEmpty()) {
            return new Saved.Gone();
        }
        Account a = found.get();
        String problem = problem(password, again);
        if (problem != null) {
            return new Saved.Problem(problem);
        }
        if (!links.use(SessionTokens.hash(token), now)) {
            return new Saved.Gone(); // used a moment ago, by another save
        }
        users.setPassword(a.name(), hashes.hashNew(password), false, null, now);
        int ended = sessions.deleteAllOf(a.name());
        record(now, a.name(), address, a.name(), "Set a new password with an e-mail link"
                + (ended == 0 ? "" : " (" + ended + (ended == 1 ? " session ended)" : " sessions ended)")));
        users.email(a.name()).ifPresent(to -> mails.passwordChanged(to, about(a, now, null, address), config.publicUrl() + "/login"));
        return new Saved.Done(a.name());
    }

    private Optional<Account> works(PasswordResets.Link link, Instant now) {
        if (link.usedAt() != null || !now.isBefore(link.expiresAt()) || !link.newest()) {
            return Optional.empty();
        }
        return users.find(link.name()).filter(a -> a.active()
                && config.allows(a.role())
                && users.email(a.name()).isPresent()
                && (a.passwordChangedAt() == null || link.createdAt().isAfter(a.passwordChangedAt())));
    }

    private String problem(String password, String again) {
        if (password == null || password.isEmpty()) {
            return "Enter a new password.";
        }
        if (!password.equals(again)) {
            return "The two passwords differ.";
        }
        String rule = hashes.problemWith(password);
        return rule == null ? null : Character.toUpperCase(rule.charAt(0)) + rule.substring(1) + ".";
    }

    private ResetMails.About about(Account a, Instant now, Instant until, String address) {
        ZoneId zone = users.timeZone(a.name()).map(ZoneId::of).orElse(consoleZone);
        String greeting = a.fullName() == null || a.fullName().isBlank() ? a.name() : a.fullName().strip().split("\\s+")[0];
        String host = java.net.URI.create(config.publicUrl()).getHost();
        return new ResetMails.About(a.name(), greeting, host, now.atZone(zone).format(WHEN) + " (" + zone.getId() + ")",
                until == null ? null : until.atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)),
                address == null ? "an unknown address" : address);
    }

    private void record(Instant now, String actor, String address, String object, String sentence) {
        audit.record(new AuditEntry(now, actor, address, AuditEntry.Kind.SECURITY, AREA, "operator",
                object.isEmpty() ? null : object, null, sentence, Map.of()));
    }

    /** A name as typed, safe to show and record: control characters replaced, at most 64 characters. */
    public static String shownName(String name) {
        return shown(name);
    }

    static String shown(String name) {
        String s = name.replaceAll("\\p{Cntrl}", "?");
        return s.length() <= MAX_NAME_IN_LOG ? s : s.substring(0, MAX_NAME_IN_LOG) + "…";
    }

    /** Every night: links older than a day go (they stopped working long before). */
    public int purge(Instant now) {
        return links.purgeBefore(now.minus(Duration.ofDays(1)));
    }
}
