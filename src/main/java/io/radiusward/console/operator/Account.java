/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import java.time.Instant;
import java.util.Locale;

/**
 * An operator as signing in, the Operators tab and the admin tool see it.
 *
 * @param passwordTemporary the password was given by an admin or the admin tool; the next login must set a new one
 * @param passwordExpiresAt when a temporary password stops working; {@code null}: it does not
 * @param lockedUntil while in the future, passwords are not even checked; {@code null} when not locked
 * @param deletedAt when it was deleted (restorable for 30 days); {@code null} unless deleted
 * @param passwordChangedAt when the password was last set; the same as {@code createdAt} if it never changed
 */
public record Account(
        String name,
        String fullName,
        String role,
        Status status,
        String passwordHash,
        boolean passwordTemporary,
        Instant passwordExpiresAt,
        int failedLogins,
        Instant lockedUntil,
        Instant lastLoginAt,
        Instant createdAt,
        String createdBy,
        Instant deletedAt,
        Instant passwordChangedAt) {

    /** An operator's state; only active operators log in and keep their sessions. */
    public enum Status {
        ACTIVE,
        DISABLED,
        DELETED;

        /** The value in {@code console_users.status}. */
        public String column() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Status of(String column) {
            return valueOf(column.toUpperCase(Locale.ROOT));
        }
    }

    /** An active operator with a permanent password, for tests and the in-memory store. */
    public static Account of(String name, String role, String passwordHash) {
        return new Account(name, "", role, Status.ACTIVE, passwordHash, false, null, 0, null, null, null, null, null, null);
    }

    public boolean active() {
        return status == Status.ACTIVE;
    }

    public boolean lockedAt(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    public boolean temporaryPasswordExpiredAt(Instant now) {
        return passwordTemporary && passwordExpiresAt != null && !passwordExpiresAt.isAfter(now);
    }

    /** Never had a password of its own: still the temporary one it was created with. */
    public boolean neverSetOwnPassword() {
        return passwordTemporary && (passwordChangedAt == null || createdAt == null
                || !passwordChangedAt.isAfter(createdAt.plusSeconds(1)));
    }

    private Account with(Status s, String full, String r, String hash, boolean temp, Instant expires, int failures,
            Instant locked, Instant login, Instant deleted) {
        return with(s, full, r, hash, temp, expires, failures, locked, login, deleted, passwordChangedAt);
    }

    private Account with(Status s, String full, String r, String hash, boolean temp, Instant expires, int failures,
            Instant locked, Instant login, Instant deleted, Instant changed) {
        return new Account(name, full, r, s, hash, temp, expires, failures, locked, login, createdAt, createdBy, deleted, changed);
    }

    Account withStatus(Status s) {
        return with(s, fullName, role, passwordHash, passwordTemporary, passwordExpiresAt, failedLogins, lockedUntil, lastLoginAt, deletedAt);
    }

    Account withFailures(int count, Instant locked) {
        return with(status, fullName, role, passwordHash, passwordTemporary, passwordExpiresAt, count, locked, lastLoginAt, deletedAt);
    }

    Account withPassword(String hash, boolean temporary, Instant expires, Instant at) {
        return with(status, fullName, role, hash, temporary, expires, 0, null, lastLoginAt, deletedAt, at);
    }

    Account withLogin(Instant at) {
        return with(status, fullName, role, passwordHash, passwordTemporary, passwordExpiresAt, 0, null, at, deletedAt);
    }

    Account withProfile(String newFullName, String newRole) {
        return with(status, newFullName, newRole, passwordHash, passwordTemporary, passwordExpiresAt, failedLogins, lockedUntil, lastLoginAt, deletedAt);
    }

    Account withDeleted(Status s, Instant at) {
        return with(s, fullName, role, passwordHash, passwordTemporary, passwordExpiresAt, failedLogins, lockedUntil, lastLoginAt, at);
    }
}
