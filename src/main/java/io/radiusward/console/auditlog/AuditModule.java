/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.auditlog;

import io.radiusward.console.common.ConsoleModule;
import io.radiusward.console.common.Roles;
import jakarta.enterprise.context.ApplicationScoped;

/** The Audit log in the navigation, for admins. */
@ApplicationScoped
public class AuditModule implements ConsoleModule {

    @Override
    public String id() {
        return "audit";
    }

    @Override
    public String label() {
        return "Audit log";
    }

    @Override
    public String path() {
        return "/audit";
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
        return "audit";
    }

    /** Core: always on (switched off it could lock admins out or hide what was done). */
    @Override
    public boolean switchable() {
        return false;
    }

    @Override
    public int order() {
        return 910;
    }
}
