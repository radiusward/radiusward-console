/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.password;

import io.radiusward.console.settings.Settings;
import io.radiusward.console.settings.SettingsRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** How passwords are hashed and how long they must be (from Settings); how long a temporary one works (configuration). */
@ApplicationScoped
public class PasswordConfig {

    @Inject
    Settings settings;

    @ConfigProperty(name = "console.password.temporary-valid", defaultValue = "7D")
    Duration temporaryValid;

    /** bcrypt cost of new hashes, 10 to 14; each step doubles the work of every guess. Weaker hashes are redone at login. */
    public int bcryptCost() {
        return settings.integer(SettingsRegistry.BCRYPT);
    }

    /** The fewest characters a new password may have. */
    public int minLength() {
        return settings.integer(SettingsRegistry.MIN_LENGTH);
    }

    /** How long a temporary password (from an admin or the admin tool) works; its first login sets a new one. */
    public Duration temporaryValid() {
        return temporaryValid;
    }
}
