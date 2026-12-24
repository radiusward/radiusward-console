/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.reset;

import io.quarkus.runtime.Startup;
import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import io.radiusward.console.settings.SettingsService;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Password reset by e-mail, from Settings: off by default; on, it needs the console's public address (links are
 * built from it, never from the request) and a mail server. Never for admins. Settings check this when saving; a
 * configuration that turns it on without them stops the console from starting.
 */
@Startup
@ApplicationScoped
public class ResetConfig {

    @Inject
    Settings settings;

    @ConfigProperty(name = "console.password-reset.per-name-per-hour", defaultValue = "3")
    int perNamePerHour;

    @ConfigProperty(name = "console.password-reset.per-address-per-hour", defaultValue = "10")
    int perAddressPerHour;

    @PostConstruct
    void check() {
        for (String r : settings.roles(SettingsRegistry.RESET_ROLES)) {
            if (!SettingsRegistry.RESET_ROLE_CHOICES.contains(r)) {
                throw new IllegalStateException("console.password-reset.roles: " + r + " can't reset by e-mail; only viewer and"
                        + " operator can (a stolen mailbox must never open an admin account)");
            }
        }
        if (!enabled()) {
            return;
        }
        if (!SettingsService.httpsOrLocal(settings.text(SettingsRegistry.PUBLIC_URL))) {
            throw new IllegalStateException("console.password-reset.enabled needs console.public-url, the address operators open"
                    + " (https://…; http only for localhost): reset links are built from it");
        }
        if (settings.text(SettingsRegistry.MAIL_HOST).isBlank() || settings.text(SettingsRegistry.MAIL_FROM).isBlank()) {
            throw new IllegalStateException("console.password-reset.enabled needs a mail server: console.mail.host and"
                    + " console.mail.from (README: Settings)");
        }
    }

    public boolean enabled() {
        return settings.bool(SettingsRegistry.RESET);
    }

    /** The console's public address without a trailing slash. */
    public String publicUrl() {
        String url = settings.text(SettingsRegistry.PUBLIC_URL).strip();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public boolean allows(String role) {
        return SettingsRegistry.RESET_ROLE_CHOICES.contains(role) && settings.roles(SettingsRegistry.RESET_ROLES).contains(role);
    }

    public Duration linkValid() {
        return settings.duration(SettingsRegistry.RESET_VALID);
    }

    public int perNamePerHour() {
        return perNamePerHour;
    }

    public int perAddressPerHour() {
        return perAddressPerHour;
    }
}
