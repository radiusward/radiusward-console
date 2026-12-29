/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import io.radiusward.console.codes.OneTimeCodes.Enrollment;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Records with a sealed secret: equal by its bytes, and never written out with it. */
class SecretRecordsTest {

    private static final Instant AT = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void aSavedSetting() {
        SettingsStore.Row row = row(1, 2);
        assertEquals(row, row(1, 2));
        assertEquals(row.hashCode(), row(1, 2).hashCode());
        assertNotEquals(row, row(1, 3));
        assertNotEquals(row, "mail.password");
        byte[] sealed = bytes(1, 2);
        for (SettingsStore.Row other : List.of(
                new SettingsStore.Row("mail.host", null, sealed, "k1", AT, "ada"),
                new SettingsStore.Row("mail.password", "", sealed, "k1", AT, "ada"),
                new SettingsStore.Row("mail.password", null, sealed, "k2", AT, "ada"),
                new SettingsStore.Row("mail.password", null, sealed, "k1", AT.plusSeconds(1), "ada"),
                new SettingsStore.Row("mail.password", null, sealed, "k1", AT, "otto"))) {
            assertNotEquals(row, other);
        }
        assertEquals("Row[key=mail.password, value=null, sealed=true, keyId=k1, updatedAt=" + AT + ", updatedBy=ada]",
                row.toString());
        assertEquals("Row[key=mail.host, value=mx, sealed=false, keyId=null, updatedAt=" + AT + ", updatedBy=ada]",
                new SettingsStore.Row("mail.host", "mx", null, null, AT, "ada").toString());
    }

    @Test
    void anOperatorsCode() {
        Enrollment e = enrollment(1, 2);
        assertEquals(e, enrollment(1, 2));
        assertEquals(e.hashCode(), enrollment(1, 2).hashCode());
        assertNotEquals(e, enrollment(1, 3));
        assertNotEquals(e, "k1");
        byte[] sealed = bytes(1, 2);
        for (Enrollment other : List.of(new Enrollment(sealed, "k2", 7L, AT), new Enrollment(sealed, "k1", 8L, AT),
                new Enrollment(sealed, "k1", 7L, AT.plusSeconds(1)))) {
            assertNotEquals(e, other);
        }
        assertEquals("Enrollment[keyId=k1, lastStep=7, setUpAt=" + AT + "]", e.toString());
    }

    private static SettingsStore.Row row(int... sealed) {
        return new SettingsStore.Row("mail.password", null, bytes(sealed), "k1", AT, "ada");
    }

    private static Enrollment enrollment(int... sealed) {
        return new Enrollment(bytes(sealed), "k1", 7L, AT);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }
}
