/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** Users in the navigation (Network): the people of the RADIUS servers' writable SQL stores (ADR 0083). */
@ApplicationScoped
public class UsersModule implements ConsoleModule {

    @Override
    public String id() {
        return "users";
    }

    @Override
    public String label() {
        return "Users";
    }

    @Override
    public String path() {
        return "/users";
    }

    @Override
    public String role() {
        return Roles.VIEWER;
    }

    @Override
    public String group() {
        return "Network";
    }

    @Override
    public String icon() {
        return "people";
    }

    @Override
    public int order() {
        return 305;
    }
}
