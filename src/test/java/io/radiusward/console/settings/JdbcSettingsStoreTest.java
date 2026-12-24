/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settings;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.radiusward.console.TestDatabase;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CONSOLE_TEST_DB_URL", matches = ".+")
class JdbcSettingsStoreTest {

    @Test
    void savesAreAtomicVersionedAndRefusedFromAnOldVersion() throws Exception {
        JdbcSettingsStore store = new JdbcSettingsStore(TestDatabase.migrated("settings_test"));
        Instant t0 = Instant.parse("2026-12-14T10:00:00Z");
        assertEquals(0, store.version());
        long v1 = store.save(0, Map.of("console.login.lock-for", new SettingsStore.Row("console.login.lock-for", "20M", null, null, t0, "ada"),
                "console.mail.password", new SettingsStore.Row("console.mail.password", null, new byte[] {1, 2, 3}, "k1", t0, "ada")),
                Set.of(), t0);
        assertEquals(1, v1);
        SettingsStore.Snapshot s = store.read();
        assertEquals(1, s.version());
        assertEquals("20M", s.rows().get("console.login.lock-for").value());
        assertArrayEquals(new byte[] {1, 2, 3}, s.rows().get("console.mail.password").sealed());
        assertEquals("k1", s.rows().get("console.mail.password").keyId());
        assertThrows(SettingsStore.Conflict.class, () -> store.save(0, Map.of(), Set.of("console.login.lock-for"), t0));
        assertEquals(2, store.save(1, Map.of(), Set.of("console.login.lock-for"), t0));
        assertFalse(store.read().rows().containsKey("console.login.lock-for"));

        SmallRyeConfig c = new SmallRyeConfigBuilder().withSources(new PropertiesConfigSource(
                Map.of("console.password.bcrypt-cost", "12"), "application.properties", 250)).build();
        store.save(2, Map.of("console.password.bcrypt-cost", new SettingsStore.Row("console.password.bcrypt-cost", "13", null, null, t0, "ada")),
                Set.of(), t0);
        assertEquals("13", Settings.resolve(c, store.read().rows(), "console.password.bcrypt-cost"), "the admin tool sees the saved value");
        SmallRyeConfig fixed = new SmallRyeConfigBuilder().withSources(new PropertiesConfigSource(
                Map.of("console.password.bcrypt-cost", "11"), "EnvConfigSource", 300)).build();
        assertEquals("11", Settings.resolve(fixed, store.read().rows(), "console.password.bcrypt-cost"), "fixed wins");
        assertEquals("15M", Settings.resolve(c, store.read().rows(), "console.session.idle-timeout"), "the default");
    }
}
