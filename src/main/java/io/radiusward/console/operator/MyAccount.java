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
import io.radiusward.console.password.PasswordHashes;
import io.radiusward.console.session.SessionStore;
import io.radiusward.console.signin.ConsoleIdentityProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * What every operator does for themselves: their password, full name and sessions. Only ever the caller's own account;
 * each change is one transaction with its audit entry.
 */
@ApplicationScoped
public class MyAccount {

    static final String AREA = "My account";

    /** The caller: name, the session they use, their address. */
    public record Me(String name, String sessionHash, String address) {}

    /** A session of mine; {@code current}: the one this request comes from. */
    public record MySession(SessionStore.Info info, boolean current) {}

    @Inject
    ConsoleUsers users;

    @Inject
    SessionStore sessions;

    @Inject
    AuditLog audit;

    @Inject
    PasswordHashes hashes;

    @Inject
    IdentityProviderManager identities;

    public Account account(Me me) {
        return users.find(me.name()).orElseThrow();
    }

    /** My live sessions, the current one first. */
    public List<MySession> sessions(Me me, Instant now) {
        String current = SessionStore.handle(me.sessionHash());
        return sessions.listOf(me.name(), now).stream()
                .map(s -> new MySession(s, s.id().equals(current)))
                .sorted((a, b) -> Boolean.compare(b.current(), a.current()))
                .toList();
    }

    /**
     * Changes my password: the current one first (through Quarkus' security, counted like a login), then the rules.
     * Every other session of mine ends; this one stays.
     *
     * @return why it was refused, or {@code null} when it was changed
     */
    @Transactional
    public String changePassword(Me me, String current, String password, String again, Instant now) {
        if (!currentPasswordRight(me, current)) {
            return "Your current password is not right.";
        }
        if (password == null || !password.equals(again)) {
            return "The two new passwords differ.";
        }
        String rule = hashes.problemWith(password);
        if (rule != null) {
            return Character.toUpperCase(rule.charAt(0)) + rule.substring(1) + ".";
        }
        if (password.equals(current)) {
            return "Choose a password different from the current one.";
        }
        saveNewPassword(me, hashes.hashNew(password), now);
        return null;
    }

    /** A wrong password is counted (the refusal is a return value, not an exception, so nothing rolls back). */
    public boolean currentPasswordRight(Me me, String current) {
        UsernamePasswordAuthenticationRequest request = new UsernamePasswordAuthenticationRequest(
                me.name(), new PasswordCredential((current == null ? "" : current).toCharArray()));
        request.setAttribute(ConsoleIdentityProvider.PURPOSE, ConsoleIdentityProvider.CURRENT_PASSWORD);
        request.setAttribute(ConsoleIdentityProvider.ADDRESS, me.address());
        try {
            identities.authenticateBlocking(request);
            return true;
        } catch (AuthenticationFailedException e) {
            return false;
        }
    }

    private void saveNewPassword(Me me, String hash, Instant now) {
        users.setPassword(me.name(), hash, false, null, now);
        int ended = sessions.deleteAllExcept(me.name(), me.sessionHash());
        record(me, now, AuditEntry.Kind.SECURITY, "Changed their own password"
                + (ended == 0 ? "" : " (" + ended + (ended == 1 ? " other session ended)" : " other sessions ended)")));
    }

    /** Sets the zone I see times in; {@code null} or empty: my browser's. Returns false for a zone that does not exist. */
    @Transactional
    public boolean saveTimeZone(Me me, String zone, Instant now) {
        String chosen = zone == null || zone.isBlank() ? null : zone.strip();
        if (chosen != null && io.radiusward.console.ViewerZone.parse(chosen).isEmpty()) {
            return false;
        }
        users.setTimeZone(me.name(), chosen);
        record(me, now, AuditEntry.Kind.CHANGE, chosen == null ? "Chose to see times in their browser's time zone"
                : "Chose to see times in " + chosen);
        return true;
    }

    @Transactional
    public void saveFullName(Me me, String fullName, Instant now) {
        Account a = account(me);
        String full = fullName == null ? "" : fullName.strip();
        if (full.length() > 200) {
            full = full.substring(0, 200);
        }
        if (full.equals(a.fullName())) {
            return;
        }
        users.updateProfile(me.name(), full, a.role());
        record(me, now, AuditEntry.Kind.CHANGE, "Changed their own full name to \"" + full + "\"");
    }

    /** Ends one of my other sessions; {@code false} if it is not mine, already gone, or the current one. */
    @Transactional
    public boolean endSession(Me me, String id, Instant now) {
        if (id == null || id.equals(SessionStore.handle(me.sessionHash()))) {
            return false;
        }
        SessionStore.Info info = sessions.listOf(me.name(), now).stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
        if (info == null || !sessions.deleteOne(me.name(), id)) {
            return false;
        }
        record(me, now, AuditEntry.Kind.SECURITY, "Ended one of their own sessions"
                + (info.address() == null ? "" : " from " + info.address()));
        return true;
    }

    @Transactional
    public int endOtherSessions(Me me, Instant now) {
        int ended = sessions.deleteAllExcept(me.name(), me.sessionHash());
        if (ended > 0) {
            record(me, now, AuditEntry.Kind.SECURITY, "Logged out their other sessions (" + ended + ")");
        }
        return ended;
    }

    private void record(Me me, Instant now, AuditEntry.Kind kind, String sentence) {
        audit.record(new AuditEntry(now, me.name(), me.address(), kind, AREA, "operator", me.name(), null, sentence, Map.of()));
    }
}
