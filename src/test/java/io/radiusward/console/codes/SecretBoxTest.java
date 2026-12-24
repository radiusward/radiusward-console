/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.codes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretBoxTest {

    @TempDir
    Path dir;

    @Test
    void aSecretComesBackOnlyWithTheSameKeyAndUnchanged() {
        SecretBox box = SecretBox.fromFile(dir.resolve("key"));
        byte[] plain = Totp.newSecret();
        byte[] sealed = box.seal(plain);
        assertFalse(java.util.Arrays.equals(plain, java.util.Arrays.copyOfRange(sealed, SecretBox.IV_BYTES, SecretBox.IV_BYTES + plain.length)));
        assertArrayEquals(plain, box.open(sealed, box.keyId()));

        SecretBox other = SecretBox.fromFile(dir.resolve("other"));
        assertThrows(IllegalStateException.class, () -> other.open(sealed, box.keyId()), "another key");
        sealed[sealed.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> box.open(sealed, box.keyId()), "changed");
    }

    @Test
    void theKeyFileIsMadeOnceReadableOnlyByTheConsoleAndKept() throws Exception {
        Path file = dir.resolve("sub").resolve("secrets.key");
        SecretBox first = SecretBox.fromFile(file);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        SecretBox again = SecretBox.fromFile(file);
        assertEquals(first.keyId(), again.keyId());
        byte[] sealed = first.seal(new byte[] {1, 2, 3});
        assertArrayEquals(new byte[] {1, 2, 3}, again.open(sealed, again.keyId()));
        assertTrue(first.keyId().matches("[0-9a-f]{16}"));
    }

    @Test
    void aBadKeyFileStopsTheConsole() throws Exception {
        Path file = dir.resolve("short");
        Files.writeString(file, "c2hvcnQ=");
        assertThrows(IllegalStateException.class, () -> SecretBox.fromFile(file));
    }
}
