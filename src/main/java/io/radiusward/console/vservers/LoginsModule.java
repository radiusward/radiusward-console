/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Login log in the navigation: every login the RADIUS servers decided. */
@ApplicationScoped
public class LoginsModule implements ConsoleModule {

    @Override
    public String id() {
        return "logins";
    }

    @Override
    public String label() {
        return "Login log";
    }

    @Override
    public String path() {
        return "/logins";
    }

    @Override
    public String role() {
        return Roles.VIEWER;
    }

    @Override
    public String group() {
        return "Monitor";
    }

    @Override
    public String icon() {
        return "logins";
    }

    @Override
    public int order() {
        return 120;
    }
}
