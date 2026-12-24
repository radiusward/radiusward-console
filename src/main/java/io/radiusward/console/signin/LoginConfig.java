/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** What wrong passwords lead to: the lock from Settings; the wait per address stays configuration. */
@ApplicationScoped
public class LoginConfig {

    @Inject
    Settings settings;

    @ConfigProperty(name = "console.login.throttle-after", defaultValue = "3")
    int throttleAfter;

    /** Wrong passwords in a row that lock an operator. */
    public int lockAfter() {
        return settings.integer(SettingsRegistry.LOCK_AFTER);
    }

    /** How long a lock lasts. */
    public Duration lockFor() {
        return settings.duration(SettingsRegistry.LOCK_FOR);
    }

    /** Wrong passwords from one address before it has to wait: 1 s, then twice as long each time, at most a minute. */
    public int throttleAfter() {
        return throttleAfter;
    }
}
