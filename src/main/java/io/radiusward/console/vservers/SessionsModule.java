/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Active sessions in the navigation: who is online now. */
@ApplicationScoped
public class SessionsModule implements ConsoleModule {

    @Override
    public String id() {
        return "sessions";
    }

    @Override
    public String label() {
        return "Active sessions";
    }

    @Override
    public String path() {
        return "/sessions";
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
        return "sessions";
    }

    @Override
    public int order() {
        return 110;
    }
}
