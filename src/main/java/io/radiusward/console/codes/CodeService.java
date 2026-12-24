/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import io.radiusward.console.audit.AuditEntry;
import io.radiusward.console.audit.AuditLog;
import io.radiusward.console.session.SessionStore;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/**
 * One-time codes: who needs one ({@code console.codes.required-for}), setting one up, checking one (or a recovery
 * code), and replacing them. A code is accepted once: its step is recorded and an older or equal one is refused.
 */
public class CodeService {

    /** What a typed code turned out to be. */
    public enum Check {
        CODE,
        RECOVERY,
        WRONG
    }

    private final OneTimeCodes codes;
    private final SecretBox box;
    private final AuditLog audit;
    private final java.util.function.Supplier<Set<String>> requiredFor;
    private final String issuer;

    public CodeService(OneTimeCodes codes, SecretBox box, AuditLog audit, Set<String> requiredFor, String issuer) {
        this.codes = codes;
        this.box = box;
        this.audit = audit;
        Set<String> fixed = Set.copyOf(requiredFor);
        this.requiredFor = () -> fixed;
        this.issuer = issuer;
    }

    /** Who needs a code, read at each sign-in, so a change in Settings applies at once. */
    public CodeService(OneTimeCodes codes, SecretBox box, AuditLog audit, java.util.function.Supplier<Set<String>> requiredFor, String issuer) {
        this.codes = codes;
        this.box = box;
        this.audit = audit;
        this.requiredFor = requiredFor;
        this.issuer = issuer;
    }

    public boolean required(String role) {
        return requiredFor.get().contains(role);
    }

    public boolean enrolled(String name) {
        return codes.find(name).isPresent();
    }

    public Set<String> enrolledNames() {
        return codes.enrolled();
    }

    public java.util.Optional<Instant> setUpAt(String name) {
        return codes.find(name).map(OneTimeCodes.Enrollment::setUpAt);
    }

    public int recoveryLeft(String name) {
        return codes.recoveryLeft(name);
    }

    /** The stage after a right password (and a new one, if it had to change): a code, setting one up, or in. */
    public SessionStore.Stage afterPassword(String name, String role) {
        if (enrolled(name)) {
            return SessionStore.Stage.CODE;
        }
        return required(role) ? SessionStore.Stage.CODE_SETUP : SessionStore.Stage.FULL;
    }

    /** What the QR code for {@code secret} holds. */
    public String uri(String name, byte[] secret) {
        return Totp.uri(issuer, name, secret);
    }

    /** Checks a typed code or recovery code and uses it up. Counting wrong ones is the caller's (the Authenticator's). */
    public Check check(String name, String typed, Instant now) {
        var enrollment = codes.find(name);
        if (enrollment.isEmpty() || typed == null) {
            return Check.WRONG;
        }
        String code = typed.replaceAll("\\s", "");
        if (code.matches("\\d{6}")) {
            byte[] secret = box.open(enrollment.get().sealedSecret(), enrollment.get().keyId());
            OptionalLong step = Totp.verify(secret, code, now, enrollment.get().lastStep());
            return step.isPresent() && codes.useStep(name, step.getAsLong()) ? Check.CODE : Check.WRONG;
        }
        if (RecoveryCodes.looksLikeOne(code) && codes.useRecovery(name, RecoveryCodes.hash(code), now)) {
            return Check.RECOVERY;
        }
        return Check.WRONG;
    }

    /**
     * Sets up a code for {@code secret} if {@code code} is right for it, replacing any earlier one.
     *
     * @return the new recovery codes, to be shown once; {@code null} if the code was wrong
     */
    @Transactional
    public List<String> enroll(String name, byte[] secret, String code, String address, Instant now) {
        OptionalLong step = Totp.verify(secret, code == null ? null : code.replaceAll("\\s", ""), now, null);
        if (step.isEmpty()) {
            return null;
        }
        boolean replacing = enrolled(name);
        List<String> recovery = RecoveryCodes.newCodes();
        codes.set(name, box.seal(secret), box.keyId(), step.getAsLong(), now, recovery.stream().map(RecoveryCodes::hash).toList());
        record(name, name, address, now, replacing ? "Moved their one-time code to a new device" : "Set up a one-time code");
        return recovery;
    }

    /** New recovery codes, the old ones stop working; shown once. */
    @Transactional
    public List<String> newRecoveryCodes(String name, String address, Instant now) {
        List<String> recovery = RecoveryCodes.newCodes();
        codes.replaceRecovery(name, recovery.stream().map(RecoveryCodes::hash).toList());
        record(name, name, address, now, "Made new recovery codes");
        return recovery;
    }

    /** Removes an operator's code; the next login sets a new one up. The caller records who did it. */
    public void clear(String name) {
        codes.clear(name);
    }

    private void record(String actor, String name, String address, Instant now, String sentence) {
        audit.record(new AuditEntry(now, actor, address, AuditEntry.Kind.SECURITY, "One-time codes", "operator", name, null,
                sentence, Map.of()));
    }
}
