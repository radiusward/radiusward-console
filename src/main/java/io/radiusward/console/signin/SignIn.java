/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.signin;

import java.time.Duration;

/** How a login ended. Every refusal looks the same to the caller; the audit log says why. */
public sealed interface SignIn {

    /** @param stage where the login goes next: a new password, a code to set up or enter, or in */
    record Success(String name, String role, io.radiusward.console.session.SessionStore.Stage stage) implements SignIn {

        public boolean mustChangePassword() {
            return stage == io.radiusward.console.session.SessionStore.Stage.PASSWORD_CHANGE;
        }
    }

    record Refused() implements SignIn {}

    /** Too many wrong passwords from this address: it says nothing about the operator, so the page may say it. */
    record Wait(Duration retryIn) implements SignIn {}
}
