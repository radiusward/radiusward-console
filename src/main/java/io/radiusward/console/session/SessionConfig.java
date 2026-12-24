/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.session;

import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * How long a login lasts ({@code console.session.*}): from Settings, so a change applies to every session at once;
 * whether the cookie is HTTPS-only stays configuration.
 */
@ApplicationScoped
public class SessionConfig {

    @Inject
    Settings settings;

    @ConfigProperty(name = "console.session.secure-cookie", defaultValue = "true")
    boolean secureCookie;

    /** A session unused this long ends. */
    public Duration idleTimeout() {
        return settings.duration(SettingsRegistry.IDLE);
    }

    /** A session ends this long after login, used or not. */
    public Duration maxAge() {
        return settings.duration(SettingsRegistry.MAX_AGE);
    }

    /** Send the cookie over HTTPS only. Switch off only for http://localhost. */
    public boolean secureCookie() {
        return secureCookie;
    }
}
