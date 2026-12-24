/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The operators' own records, where the console keeps them (PostgreSQL in production). */
public interface ConsoleUsers {

    /** After a wrong password: how many in a row now, and until when the operator is locked ({@code null}: not). */
    record Failures(int count, Instant lockedUntil) {}

    Optional<Account> find(String name);

    /** Every operator, by name. */
    List<Account> list();

    /** Whether an active admin exists; without one the console offers setup. */
    boolean anyActiveAdmin();

    /**
     * Creates the first admin, only if there is no active admin yet; two at once can never both succeed.
     *
     * @return whether it was created
     */
    boolean createFirstAdmin(NewOperator admin, Instant now);

    /** Creates an operator; fails if the name is taken. */
    void create(NewOperator operator, Instant now);

    /** Sets a new password; a lock and the count of wrong passwords go with the old one. */
    void setPassword(String name, String hash, boolean temporary, Instant expiresAt, Instant now);

    void setStatus(String name, Account.Status status);

    /** Ends a lock and the count of wrong passwords. */
    void unlock(String name);

    /** Sets the full name and role. */
    void updateProfile(String name, String fullName, String role);

    /** Marks an operator deleted; it stays restorable until purged. */
    void markDeleted(String name, String by, Instant now);

    /** Brings a deleted operator back as active, with its role. */
    void restore(String name);

    /** Removes operators deleted before {@code cutoff} for good; returns their names. */
    List<String> purgeDeletedBefore(Instant cutoff);

    /**
     * Holds changes to admins until the transaction ends, so two changes at once cannot both remove "the other" admin.
     * Call inside a transaction, before {@link #countActiveAdmins()}.
     */
    void lockAdmins();

    int countActiveAdmins();

    /** The single sign-on subject ("sub") of a member from the provider; empty for a console account. */
    Optional<String> ssoSubject(String name);

    /** Marks a member as coming from the provider, with its subject. */
    void setSsoSubject(String name, String subject);

    /** The e-mail address an admin set, if any (for password reset links). */
    Optional<String> email(String name);

    /** Sets it; {@code null}: none. */
    void setEmail(String name, String email);

    /** The time zone the operator chose (an IANA name), if any. */
    Optional<String> timeZone(String name);

    /** Sets it; {@code null}: the browser's zone. */
    void setTimeZone(String name, String zone);

    /**
     * Counts a wrong password. A lock that has run out starts the count again; reaching {@code lockAfter} locks the
     * operator for {@code lockFor}. Done in one step, so two replicas counting at once lose nothing.
     */
    Failures recordFailure(String name, Instant now, int lockAfter, Duration lockFor);

    /** After a good login: the count and lock go, the login time is kept. */
    void recordSuccess(String name, Instant now);

    /** A right password again (confirming an action): the count of wrong ones starts over, the last login unchanged. */
    void clearFailures(String name);

    /**
     * After a good login: if the stored hash is weaker than new hashes (a lower bcrypt cost), stores a new one of the
     * same password. Never fails a login: problems are only logged.
     */
    void upgradeHash(String name, String password);
}
