/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import io.radiusward.console.operator.Account;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Sessions in this process only: for development and tests. Like the PostgreSQL store, a session is read together
 * with its operator, so a disabled operator's sessions end at once and a changed role applies at the next request.
 */
public final class MemorySessionStore implements SessionStore {

    private record Entry(String name, Instant created, Instant lastSeen, Stage stage, Instant stepUp, String address, String userAgent) {}

    private final Map<String, Entry> sessions = new ConcurrentHashMap<>();
    private final java.util.function.Supplier<Duration> idle;
    private final java.util.function.Supplier<Duration> maxAge;
    private final Function<String, Optional<Account>> operators;
    private final java.util.function.Predicate<String> codeSetUp;

    public MemorySessionStore(Duration idle, Duration maxAge, Function<String, Optional<Account>> operators) {
        this(idle, maxAge, operators, name -> false);
    }

    /** @param codeSetUp whether an operator has a one-time code */
    public MemorySessionStore(Duration idle, Duration maxAge, Function<String, Optional<Account>> operators,
            java.util.function.Predicate<String> codeSetUp) {
        this(() -> idle, () -> maxAge, operators, codeSetUp);
    }

    /** Session lengths read at each use, so a change in Settings applies to every session at once. */
    public MemorySessionStore(java.util.function.Supplier<Duration> idle, java.util.function.Supplier<Duration> maxAge,
            Function<String, Optional<Account>> operators, java.util.function.Predicate<String> codeSetUp) {
        this.idle = idle;
        this.maxAge = maxAge;
        this.operators = operators;
        this.codeSetUp = codeSetUp;
    }

    @Override
    public void create(String idHash, String name, Instant now, String address, String userAgent, Stage stage) {
        sessions.put(idHash, new Entry(name, now, now, stage, null, address, userAgent));
    }

    @Override
    public Optional<Session> find(String idHash, Instant now) {
        Entry e = sessions.get(idHash);
        if (e == null || expired(e, now)) {
            return Optional.empty();
        }
        Optional<Account> operator = operators.apply(e.name()).filter(Account::active);
        if (operator.isEmpty()) {
            return Optional.empty();
        }
        sessions.replace(idHash, e, new Entry(e.name(), e.created(), now, e.stage(), e.stepUp(), e.address(), e.userAgent()));
        String role = operator.get().role();
        return Optional.of(new Session(e.name(), SessionStore.roles(role, e.stage()), e.stage(), e.stepUp(), role,
                codeSetUp.test(e.name())));
    }

    @Override
    public List<Info> listOf(String name, Instant now) {
        return sessions.entrySet().stream()
                .filter(x -> x.getValue().name().equals(name) && !expired(x.getValue(), now))
                .sorted(Comparator.comparing((Map.Entry<String, Entry> x) -> x.getValue().lastSeen()).reversed())
                .map(x -> new Info(SessionStore.handle(x.getKey()), x.getValue().created(), x.getValue().lastSeen(),
                        x.getValue().address(), x.getValue().userAgent()))
                .toList();
    }

    @Override
    public Map<String, Integer> counts(Instant now) {
        Map<String, Integer> out = new HashMap<>();
        sessions.values().stream().filter(e -> !expired(e, now)).forEach(e -> out.merge(e.name(), 1, Integer::sum));
        return out;
    }

    @Override
    public boolean deleteOne(String name, String id) {
        return sessions.entrySet().removeIf(x -> x.getValue().name().equals(name) && SessionStore.handle(x.getKey()).equals(id));
    }

    @Override
    public int deleteAllExcept(String name, String keep) {
        int before = sessions.size();
        sessions.entrySet().removeIf(x -> x.getValue().name().equals(name) && !x.getKey().equals(keep));
        return before - sessions.size();
    }

    @Override
    public void markStepUp(String idHash, Instant now) {
        sessions.computeIfPresent(idHash, (h, e) -> new Entry(e.name(), e.created(), e.lastSeen(), e.stage(), now, e.address(), e.userAgent()));
    }

    @Override
    public void delete(String idHash) {
        sessions.remove(idHash);
    }

    @Override
    public int deleteAllOf(String name) {
        int before = sessions.size();
        sessions.values().removeIf(e -> e.name().equals(name));
        return before - sessions.size();
    }

    @Override
    public int purge(Instant now) {
        int before = sessions.size();
        sessions.values().removeIf(e -> expired(e, now));
        return before - sessions.size();
    }

    private boolean expired(Entry e, Instant now) {
        return !e.lastSeen().isAfter(now.minus(idle.get())) || !e.created().isAfter(now.minus(maxAge.get()));
    }
}
