/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.operators;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Team tab in the navigation, for admins. */
@ApplicationScoped
public class OperatorsModule implements ConsoleModule {

    @Override
    public String id() {
        return "team";
    }

    @Override
    public String label() {
        return "Team";
    }

    @Override
    public String path() {
        return "/team";
    }

    @Override
    public String role() {
        return Roles.ADMIN;
    }

    @Override
    public String group() {
        return "Admin";
    }

    @Override
    public String icon() {
        return "team";
    }

    /** Core: always on (switched off it could lock admins out or hide what was done). */
    @Override
    public boolean switchable() {
        return false;
    }

    @Override
    public int order() {
        return 900;
    }
}
