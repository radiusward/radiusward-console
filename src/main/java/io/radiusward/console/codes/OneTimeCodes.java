/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Operators' one-time code secrets (encrypted) and recovery codes (hashed), where the console keeps them. */
public interface OneTimeCodes {

    /** An operator's code: the sealed secret, its key, the last step used, since when. */
    record Enrollment(byte[] sealedSecret, String keyId, Long lastStep, Instant setUpAt) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Enrollment e && Arrays.equals(sealedSecret, e.sealedSecret)
                    && Objects.equals(keyId, e.keyId) && Objects.equals(lastStep, e.lastStep)
                    && Objects.equals(setUpAt, e.setUpAt);
        }

        @Override
        public int hashCode() {
            return Objects.hash(Arrays.hashCode(sealedSecret), keyId, lastStep, setUpAt);
        }

        /** Without the secret, sealed as it is. */
        @Override
        public String toString() {
            return "Enrollment[keyId=" + keyId + ", lastStep=" + lastStep + ", setUpAt=" + setUpAt + "]";
        }
    }

    Optional<Enrollment> find(String name);

    /** The operators who have a code. */
    Set<String> enrolled();

    /** Sets up (or replaces) a code; {@code firstStep} was just used to prove it; the recovery codes are replaced. */
    void set(String name, byte[] sealedSecret, String keyId, long firstStep, Instant now, List<String> recoveryHashes);

    /** Removes the code and the recovery codes: the next login sets a new one up. */
    void clear(String name);

    /** Records {@code step} as used if it is newer than the last one; {@code false} if the code was used already. */
    boolean useStep(String name, long step);

    /** Uses up a recovery code; {@code false} if it is not one of the operator's unused codes. */
    boolean useRecovery(String name, String hash, Instant now);

    int recoveryLeft(String name);

    void replaceRecovery(String name, List<String> hashes);
}
