/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.settingspage;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Settings page in the navigation, for admins. */
@ApplicationScoped
public class SettingsModule implements ConsoleModule {

    @Override
    public String id() {
        return "settings";
    }

    @Override
    public String label() {
        return "Settings";
    }

    @Override
    public String path() {
        return "/settings";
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
        return "settings";
    }

    /** Core: always on (switched off it could lock admins out or hide what was done). */
    @Override
    public boolean switchable() {
        return false;
    }

    @Override
    public int order() {
        return 930;
    }
}
