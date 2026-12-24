/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** One-time codes in this process only (development and tests). */
public final class MemoryOneTimeCodes implements OneTimeCodes {

    private final Map<String, Enrollment> codes = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Instant>> recovery = new ConcurrentHashMap<>();

    @Override
    public Optional<Enrollment> find(String name) {
        return Optional.ofNullable(codes.get(name));
    }

    @Override
    public Set<String> enrolled() {
        return Set.copyOf(codes.keySet());
    }

    @Override
    public void set(String name, byte[] sealedSecret, String keyId, long firstStep, Instant now, List<String> recoveryHashes) {
        codes.put(name, new Enrollment(sealedSecret, keyId, firstStep, now));
        replaceRecovery(name, recoveryHashes);
    }

    @Override
    public void clear(String name) {
        codes.remove(name);
        recovery.remove(name);
    }

    @Override
    public synchronized boolean useStep(String name, long step) {
        Enrollment e = codes.get(name);
        if (e == null || (e.lastStep() != null && e.lastStep() >= step)) {
            return false;
        }
        codes.put(name, new Enrollment(e.sealedSecret(), e.keyId(), step, e.setUpAt()));
        return true;
    }

    @Override
    public synchronized boolean useRecovery(String name, String hash, Instant now) {
        Map<String, Instant> mine = recovery.get(name);
        if (mine == null || !mine.containsKey(hash) || mine.get(hash) != null) {
            return false;
        }
        mine.put(hash, now);
        return true;
    }

    @Override
    public int recoveryLeft(String name) {
        Map<String, Instant> mine = recovery.get(name);
        return mine == null ? 0 : (int) mine.values().stream().filter(v -> v == null).count();
    }

    @Override
    public void replaceRecovery(String name, List<String> hashes) {
        Map<String, Instant> fresh = new HashMap<>();
        hashes.forEach(h -> fresh.put(h, null));
        recovery.put(name, fresh);
    }
}
