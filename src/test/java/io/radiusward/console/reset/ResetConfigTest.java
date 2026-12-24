/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.radiusward.console.settings.MemorySettingsStore;
import io.radiusward.console.settings.SettingsService;
import io.radiusward.console.settings.SettingsTestSupport;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ResetConfigTest {

    private static ResetConfig config(Map<String, String> installed) {
        ResetConfig c = new ResetConfig();
        c.settings = SettingsTestSupport.settings(new MemorySettingsStore(), Map.of(), installed);
        c.perNamePerHour = 3;
        c.perAddressPerHour = 10;
        return c;
    }

    private static void refused(Map<String, String> installed, String says) {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> config(installed).check());
        assertTrue(e.getMessage().contains(says), e.getMessage());
    }

    private static Map<String, String> with(Map<String, String> base, String... kv) {
        Map<String, String> m = new HashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void turnedOnByTheConfigurationItNeedsAnHttpsAddressAndAMailServerAndNeverServesAdmins() {
        Map<String, String> mail = Map.of("console.mail.host", "smtp.example.org", "console.mail.from", "c@example.org");
        refused(Map.of("console.password-reset.enabled", "true"), "needs console.public-url");
        refused(with(mail, "console.password-reset.enabled", "true", "console.public-url", "http://console.example.org"),
                "needs console.public-url");
        refused(Map.of("console.password-reset.enabled", "true", "console.public-url", "https://console.example.org"),
                "needs a mail server");
        refused(Map.of("console.password-reset.roles", "viewer,admin"), "admin can't reset by e-mail");
        ResetConfig ok = config(with(mail, "console.password-reset.enabled", "true", "console.public-url", "https://console.example.org/"));
        assertDoesNotThrow(ok::check);
        assertEquals("https://console.example.org", ok.publicUrl(), "no trailing slash, so links have one");
        assertTrue(ok.allows("operator") && !ok.allows("admin"));
        assertEquals(Duration.ofMinutes(30), ok.linkValid());
        assertDoesNotThrow(() -> config(with(mail, "console.password-reset.enabled", "true", "console.public-url",
                "http://localhost:8080")).check());
    }

    @Test
    void offItNeedsNothing() {
        ResetConfig c = config(Map.of());
        assertDoesNotThrow(c::check);
        assertFalse(c.enabled());
        assertTrue(SettingsService.httpsOrLocal("https://x.example.org"));
        assertFalse(SettingsService.httpsOrLocal("console.example.org"));
    }
}
