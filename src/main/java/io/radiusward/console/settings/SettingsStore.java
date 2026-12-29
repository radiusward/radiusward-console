/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** The settings saved in the console: one row per setting that differs from its default, and a version. */
public interface SettingsStore {

    /** A saved setting: a value, or a sealed secret with the id of the key that sealed it. */
    record Row(String key, String value, byte[] sealed, String keyId, Instant updatedAt, String updatedBy) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Row r && Objects.equals(key, r.key) && Objects.equals(value, r.value)
                    && Arrays.equals(sealed, r.sealed) && Objects.equals(keyId, r.keyId)
                    && Objects.equals(updatedAt, r.updatedAt) && Objects.equals(updatedBy, r.updatedBy);
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, value, Arrays.hashCode(sealed), keyId, updatedAt, updatedBy);
        }

        /** Without the sealed secret. */
        @Override
        public String toString() {
            return "Row[key=" + key + ", value=" + value + ", sealed=" + (sealed != null) + ", keyId=" + keyId
                    + ", updatedAt=" + updatedAt + ", updatedBy=" + updatedBy + "]";
        }
    }

    /** The saved rows and the version they belong to, read together. */
    record Snapshot(long version, Map<String, Row> rows) {}

    /** Another save came first: the version is no longer the one the page was made from. */
    final class Conflict extends RuntimeException {
        public Conflict() {
            super("settings changed meanwhile", null, false, false);
        }
    }

    Snapshot read();

    long version();

    /**
     * Writes {@code upserts} and removes {@code removals} (back to the default) in one step, raising the version, only
     * if it is still {@code expectedVersion}.
     *
     * @return the new version
     * @throws Conflict when another save came first
     */
    long save(long expectedVersion, Map<String, Row> upserts, Set<String> removals, Instant now);
}
