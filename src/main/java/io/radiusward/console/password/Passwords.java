/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.password;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;

/** The password hashes, from {@code console.password.*}. */
public class Passwords {

    @Produces
    @ApplicationScoped
    PasswordHashes hashes(PasswordConfig config) {
        return new PasswordHashes(config::bcryptCost, config::minLength); // follows Settings
    }
}
