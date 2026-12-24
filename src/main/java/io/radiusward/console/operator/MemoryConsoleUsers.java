/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operator;

import io.radiusward.console.password.PasswordHashes;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Operators in this process only, for development and tests ({@code console.memory.operators}). Each starts with its
 * name as password — which is why the console refuses them outside development and tests.
 */
public final class MemoryConsoleUsers implements ConsoleUsers {

    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final PasswordHashes hashes;

    /** @param roles operator name → role; each operator's password is its name */
    public MemoryConsoleUsers(Map<String, String> roles, PasswordHashes hashes) {
        this.hashes = hashes;
        roles.forEach((name, role) -> accounts.put(name, Account.of(name, role, hashes.rehash(name))));
    }

    @Override
    public Optional<Account> find(String name) {
        return Optional.ofNullable(accounts.get(name));
    }

    @Override
    public List<Account> list() {
        return accounts.values().stream().sorted(Comparator.comparing(Account::name)).toList();
    }

    @Override
    public boolean anyActiveAdmin() {
        return accounts.values().stream().anyMatch(a -> a.active() && a.role().equals("admin"));
    }

    @Override
    public synchronized boolean createFirstAdmin(NewOperator admin, Instant now) {
        if (anyActiveAdmin() || accounts.containsKey(admin.name())) {
            return false;
        }
        accounts.put(admin.name(), account(admin, "admin", now));
        return true;
    }

    @Override
    public synchronized void create(NewOperator o, Instant now) {
        if (accounts.putIfAbsent(o.name(), account(o, o.role(), now)) != null) {
            throw new IllegalStateException("operators: the name " + o.name() + " is taken");
        }
    }

    private static Account account(NewOperator o, String role, Instant now) {
        return new Account(o.name(), o.fullName(), role, Account.Status.ACTIVE, o.passwordHash(), o.temporary(),
                o.passwordExpiresAt(), 0, null, null, now, o.createdBy(), null, now);
    }

    @Override
    public void setPassword(String name, String hash, boolean temporary, Instant expiresAt, Instant now) {
        change(name, a -> a.withPassword(hash, temporary, expiresAt, now));
    }

    @Override
    public void setStatus(String name, Account.Status status) {
        change(name, a -> a.withStatus(status));
    }

    @Override
    public void unlock(String name) {
        change(name, a -> a.withFailures(0, null));
    }

    @Override
    public void updateProfile(String name, String fullName, String role) {
        change(name, a -> a.withProfile(fullName, role));
    }

    @Override
    public void markDeleted(String name, String by, Instant now) {
        change(name, a -> a.withDeleted(Account.Status.DELETED, now));
    }

    @Override
    public void restore(String name) {
        change(name, a -> a.withDeleted(Account.Status.ACTIVE, null));
    }

    @Override
    public synchronized List<String> purgeDeletedBefore(Instant cutoff) {
        List<String> gone = accounts.values().stream()
                .filter(a -> a.status() == Account.Status.DELETED && a.deletedAt() != null && a.deletedAt().isBefore(cutoff))
                .map(Account::name)
                .sorted()
                .toList();
        gone.forEach(accounts::remove);
        return gone;
    }

    @Override
    public void lockAdmins() {
        // one process: the Operators service changes admins one at a time
    }

    @Override
    public int countActiveAdmins() {
        return (int) accounts.values().stream().filter(a -> a.active() && a.role().equals("admin")).count();
    }

    private final Map<String, String> subjects = new ConcurrentHashMap<>();

    @Override
    public Optional<String> ssoSubject(String name) {
        return Optional.ofNullable(subjects.get(name));
    }

    @Override
    public void setSsoSubject(String name, String subject) {
        if (subject == null) {
            subjects.remove(name);
        } else {
            subjects.put(name, subject);
        }
    }

    private final Map<String, String> emails = new ConcurrentHashMap<>();

    @Override
    public Optional<String> email(String name) {
        return Optional.ofNullable(emails.get(name));
    }

    @Override
    public void setEmail(String name, String email) {
        if (email == null) {
            emails.remove(name);
        } else {
            emails.put(name, email);
        }
    }

    private final Map<String, String> zones = new ConcurrentHashMap<>();

    @Override
    public Optional<String> timeZone(String name) {
        return Optional.ofNullable(zones.get(name));
    }

    @Override
    public void setTimeZone(String name, String zone) {
        if (zone == null) {
            zones.remove(name);
        } else {
            zones.put(name, zone);
        }
    }

    private void change(String name, java.util.function.UnaryOperator<Account> f) {
        if (accounts.computeIfPresent(name, (n, a) -> f.apply(a)) == null) {
            throw new IllegalArgumentException("no operator " + name);
        }
    }

    @Override
    public Failures recordFailure(String name, Instant now, int lockAfter, Duration lockFor) {
        Account a = accounts.computeIfPresent(name, (n, old) -> {
            boolean ranOut = old.lockedUntil() != null && !old.lockedUntil().isAfter(now);
            int count = ranOut ? 1 : old.failedLogins() + 1;
            Instant locked = count >= lockAfter ? now.plus(lockFor) : ranOut ? null : old.lockedUntil();
            return old.withFailures(count, locked);
        });
        return a == null ? new Failures(0, null) : new Failures(a.failedLogins(), a.lockedUntil());
    }

    @Override
    public void recordSuccess(String name, Instant now) {
        accounts.computeIfPresent(name, (n, old) -> old.withLogin(now));
    }

    @Override
    public void clearFailures(String name) {
        accounts.computeIfPresent(name, (n, old) -> old.withFailures(0, old.lockedUntil()));
    }

    @Override
    public void upgradeHash(String name, String password) {
        accounts.computeIfPresent(name, (n, old) -> hashes.needsRehash(old.passwordHash())
                ? old.withPassword(hashes.rehash(password), old.passwordTemporary(), old.passwordExpiresAt(), old.passwordChangedAt())
                        .withFailures(old.failedLogins(), old.lockedUntil())
                : old);
    }
}
